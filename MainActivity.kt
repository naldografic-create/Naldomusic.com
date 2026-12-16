package com.example.vocalremoverkaraoke

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.arthenica.ffmpegkit.FFmpegKit
import com.google.android.material.tabs.TabLayout
import okhttp3.*
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class MainActivity : AppCompatActivity() {

    private lateinit var fragmentContainer: FrameLayout
    private lateinit var tabLayout: TabLayout

    // Variables de audio
    private var selectedSongUri: Uri? = null
    private var processedInstrumentalFile: File? = null
    private var recordedVocalFile: File? = null
    private var mediaPlayer: MediaPlayer? = null
    private var mediaRecorder: MediaRecorder? = null
    private var isRecording = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        fragmentContainer = findViewById(R.id.fragmentContainer)
        tabLayout = findViewById(R.id.tabLayout)

        checkPermissions()
        setupTabs()
        showSection(0) // Cargar primera sección por defecto
    }

    private fun setupTabs() {
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                tab?.position?.let { showSection(it) }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    private fun showSection(position: Int) {
        fragmentContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)

        when (position) {
            0 -> setupVocalRemoverView(inflater)
            1 -> setupRecordView(inflater)
            2 -> setupConvertView(inflater)
            3 -> setupDownloadView(inflater)
        }
    }

    // --- SECCIÓN 1: VOCAL REMOVER (ELIMINAR VOZ) ---
    private fun setupVocalRemoverView(inflater: LayoutInflater) {
        val view = inflater.inflate(R.layout.layout_vocal_remover, fragmentContainer, false)
        val btnSelect = view.findViewById<Button>(R.id.btnSelectSong)
        val tvPath = view.findViewById<TextView>(R.id.tvSongPath)
        val btnProcess = view.findViewById<Button>(R.id.btnProcessVocal)
        val progress = view.findViewById<ProgressBar>(R.id.progressProcess)
        val tvStatus = view.findViewById<TextView>(R.id.tvStatus)
        val layoutPlayback = view.findViewById<LinearLayout>(R.id.layoutPlayback)
        val btnPlay = view.findViewById<Button>(R.id.btnPlayInstrumental)
        val btnDownload = view.findViewById<Button>(R.id.btnDownloadInstrumental)

        val pickSongLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                selectedSongUri = result.data?.data
                tvPath.text = selectedSongUri?.path ?: "Canción seleccionada"
            }
        }

        btnSelect.setOnClickListener {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = "audio/*" }
            pickSongLauncher.launch(intent)
        }

        btnProcess.setOnClickListener {
            if (selectedSongUri == null) {
                Toast.makeText(this, "Selecciona una canción primero", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            progress.visibility = View.VISIBLE
            tvStatus.text = "Eliminando voz... (Esto puede tomar un momento)"

            val inputFile = getFileFromUri(selectedSongUri!!)
            val outputFile = File(cacheDir, "instrumental_${System.currentTimeMillis()}.mp3")

            // Algoritmo de eliminación de voz por cancelación de fase (centro estéreo) vía FFmpeg
            // (Estándar gratuito nativo de alta eficiencia para eliminar voz del centro)
            val command = "-i \"${inputFile.absolutePath}\" -af \"pan=stereo|c0=c0-c1|c1=c1-c0\" -b:a 192k \"${outputFile.absolutePath}\""

            FFmpegKit.executeAsync(command) { session ->
                runOnUiThread {
                    progress.visibility = View.GONE
                    if (session.returnCode.isValueSuccess) {
                        processedInstrumentalFile = outputFile
                        tvStatus.text = "¡Voces eliminadas con éxito!"
                        layoutPlayback.visibility = View.VISIBLE
                    } else {
                        tvStatus.text = "Error al procesar el audio"
                    }
                }
            }
        }

        btnPlay.setOnClickListener {
            processedInstrumentalFile?.let { file ->
                mediaPlayer?.stop()
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    prepare()
                    start()
                }
            }
        }

        btnDownload.setOnClickListener {
            processedInstrumentalFile?.let { file ->
                saveToDownloads(file, "Pista_Instrumental_${System.currentTimeMillis()}.mp3", "audio/mpeg")
                Toast.makeText(this, "Guardado en Descargas como MP3", Toast.LENGTH_LONG).show()
            }
        }

        fragmentContainer.addView(view)
    }

    // --- SECCIÓN 2: GRABAR VOZ SOBRE PISTA ---
    private fun setupRecordView(inflater: LayoutInflater) {
        val view = inflater.inflate(R.layout.layout_record, fragmentContainer, false)
        val btnSelectInst = view.findViewById<Button>(R.id.btnSelectInstrumental)
        val tvTrackInfo = view.findViewById<TextView>(R.id.tvTrackInfo)
        val btnRecord = view.findViewById<Button>(R.id.btnStartRecord)
        val tvTimer = view.findViewById<TextView>(R.id.tvTimer)
        val btnMix = view.findViewById<Button>(R.id.btnMixAndSave)

        var loadedTrackUri: Uri? = null

        val pickTrackLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                loadedTrackUri = result.data?.data
                tvTrackInfo.text = "Pista: Cargada correctamente"
            }
        }

        btnSelectInst.setOnClickListener {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = "audio/*" }
            pickTrackLauncher.launch(intent)
        }

        btnRecord.setOnClickListener {
            if (loadedTrackUri == null) {
                Toast.makeText(this, "Carga primero una pista instrumental", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (!isRecording) {
                // Iniciar Grabación y Reproducción de fondo
                recordedVocalFile = File(cacheDir, "vocal_temp.3gp")
                mediaRecorder = MediaRecorder().apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.THREE_GPP)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AMR_NB)
                    setOutputFile(recordedVocalFile!!.absolutePath)
                    prepare()
                    start()
                }

                // Reproducir la pista de fondo simultáneamente
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(this@MainActivity, loadedTrackUri!!)
                    prepare()
                    start()
                }

                isRecording = true
                btnRecord.text = "Detener"
                btnRecord.setBackgroundColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                tvTimer.text = "Grabando..."
            } else {
                // Detener Grabación y Pista
                mediaRecorder?.apply {
                    stop()
                    release()
                }
                mediaRecorder = null
                mediaPlayer?.apply {
                    stop()
                    release()
                }
                mediaPlayer = null

                isRecording = false
                btnRecord.text = "Grabar Voz"
                btnRecord.setBackgroundColor(ContextCompat.getColor(this, android.R.color.holo_red_light))
                tvTimer.text = "Grabación lista"
                btnMix.isEnabled = true
            }
        }

        btnMix.setOnClickListener {
            if (recordedVocalFile != null && loadedTrackUri != null) {
                val instFile = getFileFromUri(loadedTrackUri!!)
                val mixedFile = File(cacheDir, "mezcla_${System.currentTimeMillis()}.mp3")

                // Mezclar la pista con la voz grabada usando FFmpeg
                val command = "-i \"${instFile.absolutePath}\" -i \"${recordedVocalFile!!.absolutePath}\" -filter_complex amix=inputs=2:duration=first:dropout_transition=2 -b:a 192k \"${mixedFile.absolutePath}\""

                FFmpegKit.executeAsync(command) { session ->
                    runOnUiThread {
                        if (session.returnCode.isValueSuccess) {
                            saveToDownloads(mixedFile, "Cancion_Grabada_${System.currentTimeMillis()}.mp3", "audio/mpeg")
                            Toast.makeText(this@MainActivity, "Mezcla guardada en Descargas", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(this@MainActivity, "Error al mezclar audio", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        fragmentContainer.addView(view)
    }

    // --- SECCIÓN 3: CONVERTIR MP4 A MP3 ---
    private fun setupConvertView(inflater: LayoutInflater) {
        val view = inflater.inflate(R.layout.layout_vocal_remover, fragmentContainer, false)
        val btnSelect = view.findViewById<Button>(R.id.btnSelectSong)
        val tvPath = view.findViewById<TextView>(R.id.tvSongPath)
        val btnProcess = view.findViewById<Button>(R.id.btnProcessVocal)
        val progress = view.findViewById<ProgressBar>(R.id.progressProcess)
        val tvStatus = view.findViewById<TextView>(R.id.tvStatus)

        btnSelect.text = "Seleccionar Video (.mp4)"
        btnProcess.text = "Convertir a MP3"

        var selectedVideoUri: Uri? = null

        val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                selectedVideoUri = result.data?.data
                tvPath.text = selectedVideoUri?.path ?: "Video seleccionado"
            }
        }

        btnSelect.setOnClickListener {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = "video/*" }
            pickVideoLauncher.launch(intent)
        }

        btnProcess.setOnClickListener {
            if (selectedVideoUri == null) {
                Toast.makeText(this, "Selecciona un video MP4", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            progress.visibility = View.VISIBLE
            tvStatus.text = "Convirtiendo video a MP3..."

            val videoFile = getFileFromUri(selectedVideoUri!!)
            val audioOutput = File(cacheDir, "audio_${System.currentTimeMillis()}.mp3")

            val command = "-i \"${videoFile.absolutePath}\" -vn -acodec libmp3lame -q:a 2 \"${audioOutput.absolutePath}\""

            FFmpegKit.executeAsync(command) { session ->
                runOnUiThread {
                    progress.visibility = View.GONE
                    if (session.returnCode.isValueSuccess) {
                        saveToDownloads(audioOutput, "Convertido_${System.currentTimeMillis()}.mp3", "audio/mpeg")
                        tvStatus.text = "¡Convertido y guardado en Descargas!"
                    } else {
                        tvStatus.text = "Error al convertir"
                    }
                }
            }
        }

        fragmentContainer.addView(view)
    }

    // --- SECCIÓN 4: DESCARGAR DE REDES SOCIALES ---
    private fun setupDownloadView(inflater: LayoutInflater) {
        val view = inflater.inflate(R.layout.layout_video_downloader, fragmentContainer, false)
        val etUrl = view.findViewById<EditText>(R.id.etVideoUrl)
        val btnDownload = view.findViewById<Button>(R.id.btnDownloadVideo)
        val progress = view.findViewById<ProgressBar>(R.id.downloadProgress)
        val tvStatus = view.findViewById<TextView>(R.id.tvDownloadStatus)

        btnDownload.setOnClickListener {
            val url = etUrl.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "Ingresa un enlace válido", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            progress.visibility = View.VISIBLE
            tvStatus.text = "Extrayendo y descargando video..."

            // Descarga asíncrona mediante OkHttp
            val client = OkHttpClient()
            val request = Request.Builder().url(url).build()

            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runOnUiThread {
                        progress.visibility = View.GONE
                        tvStatus.text = "Error de conexión: ${e.message}"
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!response.isSuccessful) {
                        runOnUiThread {
                            progress.visibility = View.GONE
                            tvStatus.text = "No se pudo acceder al enlace"
                        }
                        return
                    }

                    val file = File(cacheDir, "descarga_${System.currentTimeMillis()}.mp4")
                    val sink = FileOutputStream(file)
                    response.body?.byteStream()?.use { input ->
                        input.copyTo(sink)
                    }
                    sink.close()

                    runOnUiThread {
                        progress.visibility = View.GONE
                        saveToDownloads(file, "Video_Descargado_${System.currentTimeMillis()}.mp4", "video/mp4")
                        tvStatus.text = "Video descargado con éxito en la carpeta Descargas."
                    }
                }
            })
        }

        fragmentContainer.addView(view)
    }

    // --- UTILIDADES ---
    private fun getFileFromUri(uri: Uri): File {
        val tempFile = File(cacheDir, "temp_audio_${System.currentTimeMillis()}")
        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                input.copyTo(output)
            }
        }
        return tempFile
    }

    private fun saveToDownloads(file: File, fileName: String, mimeType: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }

        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        uri?.let {
            contentResolver.openOutputStream(it)?.use { output ->
                file.inputStream().use { input ->
                    input.copyTo(output)
                }
            }
        }
    }

    private fun checkPermissions() {
        val permissions = arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        )
        if (permissions.any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }) {
            ActivityCompat.requestPermissions(this, permissions, 101)
        }
    }
}
