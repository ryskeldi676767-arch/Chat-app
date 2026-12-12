package com.chat.local
import android.Manifest
import android.bluetooth.*
import android.content.*
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import java.io.*
import java.util.*

class MainActivity : AppCompatActivity() {
    val UUID_CHAT: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    lateinit var adapterBT: BluetoothAdapter
    lateinit var tvChat: TextView; lateinit var tvStatus: TextView; lateinit var etMsg: EditText; lateinit var listView: ListView
    val devices = mutableListOf<String>()
    val deviceMap = mutableMapOf<String, BluetoothDevice>()
    lateinit var listAdapter: ArrayAdapter<String>
    var socket: BluetoothSocket? = null
    var writer: PrintWriter? = null
    var receiver: BroadcastReceiver? = null
    var isCalling = false
    var recorder: AudioRecord? = null
    var player: AudioTrack? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); setContentView(R.layout.activity_main)
        tvChat = findViewById(R.id.tvChat); tvStatus = findViewById(R.id.tvStatus)
        etMsg = findViewById(R.id.etMsg); listView = findViewById(R.id.listDevices)
        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, devices)
        listView.adapter = listAdapter
        adapterBT = BluetoothAdapter.getDefaultAdapter()
        askPerms()
        if (!adapterBT.isEnabled) {
            val i = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE); startActivity(i)
        }
        findViewById<Button>(R.id.btnHost).setOnClickListener {
            val disc = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            disc.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300); startActivity(disc)
            startServer(); tvStatus.text = "Жду друга... 📡"
        }
        findViewById<Button>(R.id.btnScan).setOnClickListener { startScan() }
        listView.setOnItemClickListener { _,_,pos,_ ->
            val name = devices[pos]; val dev = deviceMap[name] ?: return@setOnItemClickListener
            connectTo(dev)
        }
        findViewById<Button>(R.id.btnSend).setOnClickListener {
            if(isCalling){ add("Во время звонка чат выключен"); return@setOnClickListener }
            val m = etMsg.text.toString(); if(m.isNotEmpty()){ writer?.println(m); writer?.flush(); add("Я: "+m); etMsg.setText("") }
        }
        findViewById<Button>(R.id.btnCall).setOnClickListener {
            if(socket == null){ add("Сначала подключись к другу!"); return@setOnClickListener }
            writer?.println("___CALL_START___"); writer?.flush()
            startVoice()
            tvStatus.text = "Звонок идёт... 📞 Говори!"
        }
        findViewById<Button>(R.id.btnEndCall).setOnClickListener {
            if(isCalling){
                writer?.println("___CALL_END___"); writer?.flush()
                Thread{ Thread.sleep(200); stopVoice(); runOnUiThread{ tvStatus.text = "Звонок закончен" } }.start()
            }
        }
    }
    fun askPerms(){
        val perms = mutableListOf<String>()
        if(Build.VERSION.SDK_INT >= 31){ perms.add(Manifest.permission.BLUETOOTH_CONNECT); perms.add(Manifest.permission.BLUETOOTH_SCAN); perms.add(Manifest.permission.BLUETOOTH_ADVERTISE) }
        perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        perms.add(Manifest.permission.RECORD_AUDIO)
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1)
    }
    fun add(s:String){ runOnUiThread{ tvChat.append("\n"+s) } }
    fun startScan(){
        try{
            devices.clear(); deviceMap.clear(); listAdapter.notifyDataSetChanged()
            for(d in adapterBT.bondedDevices){ devices.add(d.name ?: "Телефон"); deviceMap[d.name ?: "Телефон"] = d }
            listAdapter.notifyDataSetChanged()
            receiver = object: BroadcastReceiver(){
                override fun onReceive(c: Context?, intent: Intent?){
                    if(intent?.action == BluetoothDevice.ACTION_FOUND){
                        val d: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        if(d != null && d.name != null && !deviceMap.containsKey(d.name)){
                            deviceMap[d.name!!] = d; devices.add(d.name!!); listAdapter.notifyDataSetChanged()
                            tvStatus.text = "Нашёл: ${d.name} - нажми на него!"
                        }
                    }
                }
            }
            registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_FOUND))
            adapterBT.startDiscovery()
            tvStatus.text = "Ищу... 👀"
        }catch(e:SecurityException){ add("Нет разрешения Bluetooth") }
    }
    fun startServer(){
        Thread{
            try{
                val server = adapterBT.listenUsingRfcommWithServiceRecord("Chat", UUID_CHAT)
                val s = server.accept()
                setup(s)
                server.close()
            }catch(e:Exception){ add("Ошибка хоста: "+e.message) }
        }.start()
    }
    fun connectTo(dev: BluetoothDevice){
        tvStatus.text = "Подключаюсь к ${dev.name}..."
        Thread{
            try{
                adapterBT.cancelDiscovery()
                val s = dev.createRfcommSocketToServiceRecord(UUID_CHAT)
                s.connect(); setup(s)
            }catch(e:Exception){ add("Не подключился: Сопрягитесь в настройках Bluetooth сначала!") }
        }.start()
    }
    fun setup(s: BluetoothSocket){
        socket = s
        runOnUiThread{ tvStatus.text = "Подключён ✅ Пиши!" }
        writer = PrintWriter(s.outputStream, true)
        Thread{
            val input = s.inputStream
            val buf = ByteArray(1024)
            var textBuf = ""
            try{
                while(true){
                    if(isCalling){
                        val read = input.read(buf)
                        if(read > 0) player?.write(buf, 0, read)
                    } else {
                        val b = input.read()
                        if(b == -1) break
                        if(b == 10){
                            val line = textBuf; textBuf = ""
                            if(line == "___CALL_START___"){
                                runOnUiThread{ tvStatus.text = "Входящий звонок... 📞" }
                                startVoice()
                            } else if(line == "___CALL_END___"){
                                stopVoice()
                                runOnUiThread{ tvStatus.text = "Звонок закончен" }
                            } else if(line.isNotEmpty()){
                                add("Друг: "+line)
                            }
                        } else {
                            textBuf += b.toChar()
                        }
                    }
                }
            }catch(e:Exception){}
        }.start()
    }
    fun startVoice(){
        if(isCalling) return
        isCalling = true
        val sampleRate = 8000
        val bufSize = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        try{
            recorder = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
            player = AudioTrack(android.media.AudioManager.STREAM_VOICE_CALL, sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize, AudioTrack.MODE_STREAM)
            recorder?.startRecording()
            player?.play()
        }catch(e:Exception){ add("Нет доступа к микрофону"); isCalling = false; return }
        Thread{
            val buf = ByteArray(1024)
            while(isCalling){
                try{
                    val read = recorder?.read(buf, 0, buf.size) ?: 0
                    if(read > 0) socket?.outputStream?.write(buf, 0, read)
                }catch(e:Exception){ break }
            }
        }.start()
    }
    fun stopVoice(){
        isCalling = false
        try{ recorder?.stop(); recorder?.release() }catch(e:Exception){}
        try{ player?.stop(); player?.release() }catch(e:Exception){}
        recorder = null; player = null
    }
    override fun onDestroy(){ super.onDestroy(); try{ receiver?.let{ unregisterReceiver(it) } }catch(e:Exception){} }
}
