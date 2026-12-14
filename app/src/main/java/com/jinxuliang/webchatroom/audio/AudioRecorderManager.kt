package com.jinxuliang.webchatroom.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 音频录制与播放管理器。
 *
 * 使用 [AudioRecord] 采集 PCM 原始数据，通过 [MediaCodec] 实时编码为 AAC，
 * 再由 [MediaMuxer] 封装为 .m4a 文件。播放使用 [android.media.MediaPlayer]。
 */
@Singleton
class AudioRecorderManager @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "AudioPlayback"
        private const val SAMPLE_RATE = 44100
        private const val CHANNEL_COUNT = 1
        private const val BIT_RATE = 64000

        /** 等录音线程退出的上限：正常情况下一个读缓冲周期（约 90ms）内就返回。 */
        private const val THREAD_JOIN_MS = 5000L

        /** AAC 固定一帧 1024 个样本；16-bit 单声道下即 2048 字节。 */
        private const val AAC_FRAME_SAMPLES = 1024

        /** 一轮最多喂 8 帧（约 186ms）：read 是阻塞调用，chunk 越大松手后等收尾越久。 */
        private const val MAX_CHUNK_FRAMES = 8

        /** EOS 后排空编码器的上限。AAC flush 一般几十毫秒，500ms 已经留得很足。 */
        private const val EOS_DRAIN_MS = 500L
    }

    private var audioRecord: AudioRecord? = null
    @Volatile
    private var isRecordingActive = false
    private var outputFile: File? = null

    @Volatile
    private var currentAmplitude: Float = 0f

    // 收尾等待挪到 Dispatchers.IO 之后，这个字段改成"IO 线程写、主线程读"，
    // startRecording() 靠它判断上一段是否还在收尾，必须看得见最新值。
    @Volatile
    private var recordingThread: Thread? = null

    // --- Playback ---
    private var player: android.media.MediaPlayer? = null
    private var onCompletionListener: (() -> Unit)? = null

    val isPlaying: Boolean
        get() = player?.isPlaying == true

    private var _currentPlayingPath: String? = null
    val playingFilePath: String? get() = _currentPlayingPath

    // --- Recording ---

    /**
     * 开始录音。
     *
     * @return 本次录音的输出文件；已有录音在录或在收尾、或采集设备起不来时返回 null。
     */
    @SuppressLint("MissingPermission")
    fun startRecording(): File? {
        // 重入保护：多指同按时 ACTION_DOWN 会连着来两次。
        // 第二路采集抢的是同一个麦克风，更要命的是 audioRecord / outputFile /
        // recordingThread 三个字段被就地覆盖，第一段录音的线程从此没人 join 也没人停，
        // 带着一直为真的 isRecordingActive 空转下去。
        //
        // 后半边的 recordingThread != null 是收尾窗口：stopRecording() 改为协程等待后，
        // 主线程不再被 join 冻住，isRecordingActive 已经置假而上一段线程还在排空 EOS，
        // 此刻按下同样会开出第二段。放它进来等于同时跑两路编码、字段再被覆盖一次。
        if (isRecordingActive || recordingThread != null) {
            Log.w(TAG, "已有录音在录制或收尾中，忽略本次 startRecording")
            return null
        }

        val m4aFile = uniqueOutputFile()
        outputFile = m4aFile

        val bufferSize = maxOf(
            AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            4096
        )
        // 一轮喂给编码器多少 PCM。样本数组、字节数组、KEY_MAX_INPUT_SIZE 三处都由这一个数派生：
        // 原来字节数组写死 ByteArray(8192)、样本数组却按机型的 minBufferSize 走，两个来源一旦错开
        // （minBufferSize 超过 8192 的机型），拷贝那圈就把 byteOffset 顶出界，
        // ArrayIndexOutOfBounds 打断录音线程，这段音频就只录到一半。
        //
        // 向上取整到完整的 AAC 帧：每轮都是整数帧，编码器不用自己攒半帧，PTS 也按整帧走。
        // 封顶 8 帧是因为 AudioRecord.read 会阻塞到凑满请求长度，chunk 太大松手后收尾就慢。
        val chunkSamples = ((bufferSize / 2 + AAC_FRAME_SAMPLES - 1) / AAC_FRAME_SAMPLES)
            .coerceIn(1, MAX_CHUNK_FRAMES) * AAC_FRAME_SAMPLES
        // 16-bit 单声道：一个样本 2 字节
        val chunkBytes = chunkSamples * 2

        // MediaMuxer 一构造就创建了文件并占住 fd，准备阶段中途抛出时得有人 release：
        // 否则那份 0 字节残文件既挂着句柄，又永远留在 filesDir 里当幽灵条目。
        var createdMuxer: MediaMuxer? = null
        return try {
            val record = AudioRecord(
                android.media.MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            audioRecord = record
            // 麦克风被别的 App 占着、或权限实际没生效时，构造函数照样返回对象，
            // 但 state 是 UNINITIALIZED：后面每次 read 只回错误码，
            // 一路"成功"录完只剩一个空文件。在这儿就断掉，交给 catch 收拾。
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("AudioRecord 未能初始化")
            }

            // Set up MediaCodec AAC encoder
            val mediaFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNEL_COUNT).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, chunkBytes)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            // Set up MediaMuxer
            val muxer = MediaMuxer(m4aFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            createdMuxer = muxer
            var trackIndex = -1
            var muxerStarted = false

            isRecordingActive = true
            record.startRecording()

            val bufferInfo = MediaCodec.BufferInfo()

            recordingThread = Thread {
                val pcmBuffer = ShortArray(chunkSamples)
                val pcmByteBuffer = ByteArray(chunkBytes)
                // 已送进编码器的样本总数，用来推 PTS。只在本线程内可见，
                // 每录一段都从 0 重新开始，不会把上一轮的时间轴带过来。
                var samplesQueued = 0L

                /**
                 * 第一帧输出到来时建 track 并启动 muxer，只能做一次。
                 *
                 * 两个排空循环都要能触发它：AAC 编码器本身有两三帧的延迟，很短的录音
                 * 在主循环里一帧输出都拿不到，第一帧是 EOS 排空阶段才吐出来的。那时
                 * 只认 muxerStarted 就等于把整段音频丢掉，只剩下一个 0 字节文件。
                 */
                fun openMuxerTrackIfNeeded(): Boolean {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    return muxerStarted
                }

                try {
                    while (isRecordingActive) {
                        // 1. Read PCM from AudioRecord
                        // 读闭包里的这一份采集对象，不回读 audioRecord 字段：收尾等待挪到后台后，
                        // 第二段录音可能已经把字段换成新实例，回读等于让旧线程去啃新麦克风、
                        // 把样本喂进自己那台旧编码器。
                        // 采集对象被 release 之后 read 只会返回错误码，那时同样退出循环交给 EOS 收尾。
                        val read = record.read(pcmBuffer, 0, pcmBuffer.size)
                        if (read < 0) break
                        if (read == 0) continue

                        // 2. Calculate amplitude for UI animation
                        var maxSample = 0
                        for (i in 0 until read) {
                            val sample = abs(pcmBuffer[i].toInt())
                            if (sample > maxSample) maxSample = sample
                        }
                        currentAmplitude = (maxSample.toFloat() / 4000f).coerceIn(0f, 1f)

                        // 3. Convert PCM shorts to bytes and feed to encoder
                        var byteOffset = 0
                        for (i in 0 until read) {
                            pcmByteBuffer[byteOffset++] = (pcmBuffer[i].toInt() and 0xFF).toByte()
                            pcmByteBuffer[byteOffset++] = (pcmBuffer[i].toInt() shr 8 and 0xFF).toByte()
                        }
                        val pcmByteCount = read * 2

                        // Feed input to MediaCodec
                        val inputIndex = encoder.dequeueInputBuffer(10000)
                        if (inputIndex >= 0) {
                            val inputBuffer = encoder.getInputBuffer(inputIndex)!!
                            inputBuffer.clear()
                            inputBuffer.put(pcmByteBuffer, 0, pcmByteCount)
                            // PTS 必须跟着样本数往前走：写死 0 的话 MediaMuxer 拿每一帧
                            // 的 presentationTimeUs 差去填 stts，全为 0 就得出 0 时长的文件，
                            // 播放进度条和元数据时长都白搭。编码器会把这个 PTS 原样带到输出帧上。
                            val presentationTimeUs = samplesQueued * 1_000_000L / SAMPLE_RATE
                            encoder.queueInputBuffer(inputIndex, 0, pcmByteCount, presentationTimeUs, 0)
                            // 取样本数而不是字节数换算：read 返回的是 short 个数，单声道下即样本数。
                            // 这一帧没排进编码器（inputIndex < 0）时不累加，时间轴才不会凭空多出一截。
                            samplesQueued += read
                        }

                        // 4. Drain encoder output to MediaMuxer
                        var outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10000)
                        while (outputIndex >= 0) {
                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0 && openMuxerTrackIfNeeded()) {
                                val outputBuffer = encoder.getOutputBuffer(outputIndex)
                                outputBuffer?.position(bufferInfo.offset)
                                outputBuffer?.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outputBuffer!!, bufferInfo)
                            }
                            encoder.releaseOutputBuffer(outputIndex, false)
                            outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
                        }
                    }

                    // 5. Signal EOS and drain remaining
                    val inputIndex = encoder.dequeueInputBuffer(10000)
                    if (inputIndex >= 0) {
                        // EOS 帧 size 为 0，不写进 muxer，但 PTS 仍续着时间轴，保持单调
                        val presentationTimeUs = samplesQueued * 1_000_000L / SAMPLE_RATE
                        encoder.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }

                    // EOS 之后编码器才把最后几帧吐出来，中间通常要空手回来好几趟：
                    // 原来的循环把 -1（这会儿还没有）当成"排空结束"，第一次 10ms 内没东西就退出，
                    // 收尾等于没做——结尾那几百毫秒连同 EOS 前所有还压在编码器里的帧全丢了，
                    // 文件结构完好、内容却短一截。改成只认输出侧的 EOS 标志，
                    // 再加一个总时限，免得编码器卡住把这个线程吊死（join 只有 5 秒预算）。
                    val drainDeadline = SystemClock.elapsedRealtime() + EOS_DRAIN_MS
                    var sawEndOfStream = false
                    while (!sawEndOfStream && SystemClock.elapsedRealtime() < drainDeadline) {
                        val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10000)
                        // 只有非负返回值才是输出缓冲的序号。-2 是"输出格式又变了"、-3 是"缓冲列表变了"，
                        // 这几种返回下 bufferInfo 压根没被填过：原来负数也落进循环体，
                        // 拿旧的 size 去 getOutputBuffer(-2)、或者干脆 releaseOutputBuffer(-2)，
                        // 都抛 IllegalStateException 把收尾截停在 catch 里，最后那几帧就再没进 muxer。
                        if (outputIndex >= 0) {
                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                // 与主循环同一口径：CSD 是编码说明、不是音频帧，写进 muxer 只会多一条没时长的样本
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0 && openMuxerTrackIfNeeded()) {
                                val outputBuffer = encoder.getOutputBuffer(outputIndex)
                                outputBuffer?.position(bufferInfo.offset)
                                outputBuffer?.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outputBuffer!!, bufferInfo)
                            }
                            encoder.releaseOutputBuffer(outputIndex, false)
                            sawEndOfStream = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        }
                    }
                } catch (e: Exception) {
                    // 只 printStackTrace 的话，机型上录音线程一断就什么都查不到，
                    // 界面却照常给出一个时长很短的文件，看不出是异常收尾。
                    Log.e(TAG, "录音线程异常退出，这段音频被截短：${e.javaClass.simpleName} ${e.message}", e)
                } finally {
                    try { encoder.stop() } catch (_: Exception) {}
                    encoder.release()
                    if (muxerStarted) {
                        try { muxer.stop() } catch (_: Exception) {}
                    }
                    // release 不能跟着 muxerStarted 一起跳过：MediaMuxer 构造时文件已落盘，
                    // 不 release 就等于既挂着 fd，又留下一份谁也不会清的 0 字节条目。
                    try { muxer.release() } catch (_: Exception) {}
                    if (!muxerStarted) {
                        // 一个样本都没封装成功，这份文件必然是空壳
                        deleteIfEmpty(m4aFile)
                    }
                }
            }
            recordingThread?.start()
            m4aFile
        } catch (e: Exception) {
            e.printStackTrace()
            cleanupRecording()
            // 走到这儿录音线程必然还没跑起来（start 之后没有任何可抛的语句），
            // 放手这个 muxer 不会和线程里的收尾抢同一个实例。
            try {
                createdMuxer?.release()
            } catch (_: Exception) {
            }
            outputFile = null
            deleteIfEmpty(m4aFile)
            null
        }
    }

    /**
     * 结束录音并取出结果。
     *
     * 挂起函数：等录音线程收尾的那几秒切到 Dispatchers.IO，主线程照常响应。
     * 收尾期间再次按下录音按钮会被 startRecording() 拒掉，返回值由界面给出提示。
     */
    suspend fun stopRecording(): RecordingResult? {
        val m4aFile = outputFile
        val finalized = stopRecordingThread()
        currentAmplitude = 0f

        if (!finalized) {
            // 线程没在超时里退出，说明 muxer.stop() 还没跑：文件只写了一半 mdat，
            // 做索引用的 moov 箱是空的，任何播放器都解析不出来。
            // 留着它，管理页就多一条放不出、还能被点出去发的条目，直接作废。
            // 线程之后自己收尾时落到的是已 unlink 的那个 inode，原地不会复活。
            Log.w(TAG, "录音收尾超时，作废半截文件：$m4aFile")
            m4aFile?.let { discardHalfWrittenFile(it) }
            return null
        }

        if (m4aFile == null) return null

        if (!m4aFile.exists() || m4aFile.length() == 0L) {
            // 按下即松手就是这条路：空壳文件不摘掉，管理页必然列出一条 00:00 的幽灵条目，
            // 而它还能被再发出去，对端拿到就是一条放不出来的音频。
            deleteIfEmpty(m4aFile)
            return null
        }

        // 时长一律从音频容器里读，不再拿墙钟差顶替：按下到松手之间夹着权限弹窗、
        // 编码线程启动和 EOS 收尾，墙钟差把这些全算进去，同一段录音在试听框和管理页
        // 能差出几百毫秒。容器里读不出来就照实给 0，两处至少报同一个数，对不上时也好查。
        val duration = withContext(Dispatchers.IO) { getAudioDuration(m4aFile) }
        return RecordingResult(m4aFile, duration)
    }

    fun getMaxAmplitude(): Float = currentAmplitude

    // --- Playback ---

    /**
     * 播放语音文件。
     *
     * @return 是否真的开播。坏文件、被系统清掉的缓存、解码器不认的容器都返回 false，
     *         由调用方回滚界面上的"正在播放"标记并给提示。
     */
    fun play(filePath: String, onCompletion: () -> Unit = {}): Boolean {
        stopPlayback()
        onCompletionListener = onCompletion
        // 手工建实例再逐步进入状态机：原先写在 apply 里，setDataSource/prepare 一抛，
        // 对象还没赋给 player 字段就飞了，失败路径上没有任何人 release 它。
        val mediaPlayer = android.media.MediaPlayer()
        mediaPlayer.setOnCompletionListener { finishPlayback(it, notify = true) }
        mediaPlayer.setOnErrorListener { mp, what, extra ->
            // 容器头完好、音频流坏掉时异常不会抛，只从这里冒出来。
            Log.w(TAG, "播放中断 path=$filePath what=$what extra=$extra")
            finishPlayback(mp, notify = true)
            true
        }
        return try {
            mediaPlayer.setDataSource(filePath)
            mediaPlayer.prepare()
            mediaPlayer.start()
            player = mediaPlayer
            _currentPlayingPath = filePath
            true
        } catch (e: Exception) {
            // 0 字节文件、半截文件、缓存被回收都会到这里。
            // 把异常抛回点击回调等于整个 App 陪葬，这里只回滚状态。
            Log.w(TAG, "无法播放 $filePath：${e.javaClass.simpleName} ${e.message}")
            finishPlayback(mediaPlayer, notify = false)
            false
        }
    }

    fun stopPlayback() {
        finishPlayback(player, notify = false)
    }

    /**
     * 回收播放器并清空播放状态。notify 决定是否把"播放结束"回传给界面：
     * 出错前已经告诉过界面正在播放，就必须补一声，否则那条气泡永远停在播放态。
     */
    private fun finishPlayback(mediaPlayer: android.media.MediaPlayer?, notify: Boolean) {
        player = null
        _currentPlayingPath = null
        val listener = onCompletionListener
        onCompletionListener = null
        if (mediaPlayer != null) {
            try {
                // 只 release 不 stop：Error 态下 stop() 抛 IllegalStateException，
                // 两者挤在同一个 try 里就等于让 release 跟着被跳过。
                mediaPlayer.release()
            } catch (e: Exception) {
                Log.w(TAG, "释放播放器失败：${e.message}")
            }
        }
        if (notify) {
            listener?.invoke()
        }
    }

    fun pausePlayback() {
        try {
            player?.pause()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun resumePlayback() {
        try {
            player?.start()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun getPlaybackPosition(): Int {
        return try {
            player?.currentPosition ?: 0
        } catch (e: Exception) {
            0
        }
    }

    fun getPlaybackDuration(): Int {
        return try {
            player?.duration ?: 0
        } catch (e: Exception) {
            0
        }
    }

    fun deleteRecording(filePath: String): Boolean {
        if (_currentPlayingPath == filePath) {
            stopPlayback()
        }
        return try {
            File(filePath).delete()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    // --- Load existing recordings ---

    fun loadRecordings(): List<RecordingItem> {
        val dir = context.filesDir
        val files = dir.listFiles { file ->
            // 空文件一律不进列表：录音失败残留的空壳已在各处清掉了，
            // 但进程被系统杀掉时 finally 根本不会跑，那种遗留只能在这儿挡住。
            file.isFile && file.length() > 0L &&
                (file.name.endsWith(".m4a") || file.name.endsWith(".wav"))
        } ?: return emptyList()
        return files
            .sortedByDescending { it.lastModified() }
            .map { file ->
                val duration = getAudioDuration(file)
                RecordingItem(
                    fileName = file.nameWithoutExtension,
                    durationMs = duration,
                    filePath = file.absolutePath,
                    fileSizeBytes = file.length()
                )
            }
    }

    // --- Release ---

    fun release() {
        // 界面销毁时没人等这个结果，阻塞收尾反而简单：让线程写完 moov 再走。
        stopRecordingThreadBlocking()
        stopPlayback()
    }

    // --- Private helpers ---

    /**
     * 让录音线程退出，再释放采集资源。release() 直接用，stopRecording() 走 IO 线程包一层。
     *
     * 顺序不能调：先置 isRecordingActive = false，线程才跳得出循环、
     * 走到 finally 去 release encoder/muxer 并给 m4a 收尾；然后 join 等它真退出；
     * 最后才动 AudioRecord。反过来先 release 采集对象，线程里 read 恒返回错误码
     * 而循环条件仍为真，就变成一颗占满 CPU、永不退出的空转，
     * encoder、muxer、线程连同麦克风全部泄漏——Manager 是 @Singleton，这份状态会一路带到下次进入界面。
     *
     * 这里头是阻塞等待，给不需要结果的 release() 用；界面按下松手走 stopRecordingThread()，
     * 那个版本把这段挪到 Dispatchers.IO 上跑，不再冻住主线程。
     *
     * @return 录音线程是否在超时前退出。false 意味着它还在排空 EOS、muxer 还没写 moov 箱，
     *         输出文件当下不可用，调用方据此决定要不要作废。
     */
    private fun stopRecordingThreadBlocking(): Boolean {
        isRecordingActive = false
        val thread = recordingThread
        try {
            thread?.join(THREAD_JOIN_MS)
        } catch (_: InterruptedException) {
            // 等待被打断也要继续把资源收尾，同时把中断标志交还给调用方
            Thread.currentThread().interrupt()
        }
        recordingThread = null
        cleanupRecording()
        // join 到点就正常返回，不抛异常也不带结果，只能回查线程还在不在
        return thread?.isAlive != true
    }

    /** 协程版收尾：最多 THREAD_JOIN_MS 的等待压在 IO 线程上，调用方只是挂起。 */
    private suspend fun stopRecordingThread(): Boolean =
        withContext(Dispatchers.IO) { stopRecordingThreadBlocking() }

    /**
     * 挑一个还没人占用的输出文件。
     *
     * 文件名原来只精确到秒，同一秒内录两段必然算出同一条路径，后一段直接把前一段盖掉。
     * 补上毫秒，再用 exists() 兜底（同一毫秒起录，或正好撞上历史文件）。
     */
    private fun uniqueOutputFile(): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault()).format(Date())
        var candidate = File(context.filesDir, "recording_$stamp.m4a")
        var seq = 1
        while (candidate.exists()) {
            candidate = File(context.filesDir, "recording_${stamp}_$seq.m4a")
            seq++
        }
        return candidate
    }

    /** 只删确认是空壳的录音文件。有内容就不动，免得误删真录到那段。 */
    private fun deleteIfEmpty(file: File) {
        try {
            if (file.exists() && file.length() == 0L) {
                file.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "清理空录音文件失败：${e.message}")
        }
    }

    /**
     * 删掉收尾超时留下的半截录音。和 deleteIfEmpty 反着来：这里要清的恰恰是有内容的，
     * 没写 moov 箱的 m4a 只是一堆没人认得的 mdat 字节，留着只会误导人再发一次。
     */
    private fun discardHalfWrittenFile(file: File) {
        try {
            if (file.exists() && !file.delete()) {
                Log.w(TAG, "半截录音删除失败，它会留在管理页列表里：${file.name}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "删除半截录音异常：${e.message}")
        }
    }

    private fun cleanupRecording() {
        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        try {
            audioRecord?.release()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        audioRecord = null
    }

    /**
     * 从容器元数据读时长（毫秒），读不出来给 0。
     *
     * 试听框、管理页、重连后恢复的列表全部走这里，时长的口径只有一处。
     * release 在 API 29 上是会抛 IOException 的：finally 里抛出来会把已经算好的返回值吞掉，
     * stopRecording 也就能跟着抛进启动它的协程里，所以这一步必须自己咽下。
     */
    private fun getAudioDuration(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durationStr?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            Log.w(TAG, "读时长失败 ${file.name}：${e.javaClass.simpleName} ${e.message}")
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }
}

data class RecordingResult(
    val file: File,
    val durationMs: Long
)

data class RecordingItem(
    val fileName: String,
    val durationMs: Long,
    val filePath: String,
    val fileSizeBytes: Long = 0L
)
