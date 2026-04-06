package com.btmsg

import android.Manifest
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.*

class MainActivity : AppCompatActivity() {

    // ── UUIDs for our custom BLE GATT service ──
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("12345678-1234-5678-1234-56789abcdef0")
        val MSG_CHAR_UUID: UUID = UUID.fromString("12345678-1234-5678-1234-56789abcdef1")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val PERM_REQ = 100
    }

    // ── BLE objects ──
    private lateinit var btManager: BluetoothManager
    private lateinit var btAdapter: BluetoothAdapter
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var gattServer: BluetoothGattServer? = null
    private var gattClient: BluetoothGatt? = null
    private var msgCharacteristic: BluetoothGattCharacteristic? = null
    private var connectedDevice: BluetoothDevice? = null
    private var isHost = true
    private var myName = ""
    private var peerName = ""

    // ── UI ──
    private lateinit var screenSetup: LinearLayout
    private lateinit var screenChat: LinearLayout
    private lateinit var etName: EditText
    private lateinit var btnHost: Button
    private lateinit var btnGuest: Button
    private lateinit var btnStart: Button
    private lateinit var tvStatus: TextView
    private lateinit var llMessages: LinearLayout
    private lateinit var scrollMessages: ScrollView
    private lateinit var etMessage: EditText
    private lateinit var btnSend: Button
    private lateinit var tvPeerName: TextView

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        setupUI()
        requestPermissions()
    }

    private fun bindViews() {
        screenSetup = findViewById(R.id.screenSetup)
        screenChat = findViewById(R.id.screenChat)
        etName = findViewById(R.id.etName)
        btnHost = findViewById(R.id.btnHost)
        btnGuest = findViewById(R.id.btnGuest)
        btnStart = findViewById(R.id.btnStart)
        tvStatus = findViewById(R.id.tvStatus)
        llMessages = findViewById(R.id.llMessages)
        scrollMessages = findViewById(R.id.scrollMessages)
        etMessage = findViewById(R.id.etMessage)
        btnSend = findViewById(R.id.btnSend)
        tvPeerName = findViewById(R.id.tvPeerName)
    }

    private fun setupUI() {
        btnHost.setOnClickListener { selectRole(true) }
        btnGuest.setOnClickListener { selectRole(false) }
        btnStart.setOnClickListener { startApp() }
        btnSend.setOnClickListener { sendMessage() }
        etMessage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendMessage(); true } else false
        }
        selectRole(true)
    }

    private fun selectRole(host: Boolean) {
        isHost = host
        val activeColor = getColor(R.color.accent)
        val inactiveColor = getColor(R.color.bg3)
        val activeText = getColor(R.color.white)
        val inactiveText = getColor(R.color.text2)
        btnHost.setBackgroundColor(if (host) activeColor else inactiveColor)
        btnHost.setTextColor(if (host) activeText else inactiveText)
        btnGuest.setBackgroundColor(if (!host) activeColor else inactiveColor)
        btnGuest.setTextColor(if (!host) activeText else inactiveText)
        tvStatus.text = if (host) "المضيف: سيُعلن عن نفسه وينتظر الضيف" else "الضيف: سيبحث عن المضيف ويتصل به"
    }

    private fun startApp() {
        myName = etName.text.toString().trim()
        if (myName.isEmpty()) { etName.error = "أدخل اسمك"; return }

        btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        btAdapter = btManager.adapter ?: run { toast("جهازك لا يدعم البلوتوث"); return }

        if (!btAdapter.isEnabled) { toast("يُرجى تفعيل البلوتوث أولاً"); return }

        showChat()
        if (isHost) startHost() else startGuest()
    }

    // ══ HOST: Advertise + GATT Server ══
    private fun startHost() {
        setStatus("جارٍ الإعلان عبر البلوتوث...", "#F5C842")
        setupGattServer()
        startAdvertising()
    }

    private fun setupGattServer() {
        gattServer = btManager.openGattServer(this, gattServerCallback)

        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            MSG_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_WRITE or
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        val cccd = BluetoothGattDescriptor(CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_WRITE or BluetoothGattDescriptor.PERMISSION_READ)
        characteristic.addDescriptor(cccd)
        service.addCharacteristic(characteristic)
        gattServer?.addService(service)
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedDevice = device
                peerName = device.name ?: "ضيف"
                mainHandler.post {
                    stopAdvertising()
                    setStatus("متصل ✓", "#22c984")
                    tvPeerName.text = peerName
                    addSysMsg("اتصل بك: $peerName")
                    enableInput(true)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                mainHandler.post {
                    addSysMsg("انقطع الاتصال")
                    setStatus("انقطع الاتصال", "#ff5757")
                    enableInput(false)
                }
            }
        }

        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int,
            characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean,
            responseNeeded: Boolean, offset: Int, value: ByteArray) {
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            val msg = String(value, Charsets.UTF_8)
            mainHandler.post { handleIncoming(msg) }
        }

        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int,
            descriptor: BluetoothGattDescriptor, preparedWrite: Boolean,
            responseNeeded: Boolean, offset: Int, value: ByteArray) {
            descriptor.value = value
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }
    }

    private fun startAdvertising() {
        advertiser = btAdapter.bluetoothLeAdvertiser ?: run {
            setStatus("جهازك لا يدعم الإعلان BLE", "#ff5757"); return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(android.os.ParcelUuid(SERVICE_UUID))
            .build()
        advertiser?.startAdvertising(settings, data, advertiseCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            mainHandler.post { setStatus("📡 ينتظر الضيف...", "#F5C842") }
        }
        override fun onStartFailure(errorCode: Int) {
            mainHandler.post { setStatus("فشل الإعلان (خطأ $errorCode)", "#ff5757") }
        }
    }

    private fun stopAdvertising() { advertiser?.stopAdvertising(advertiseCallback) }

    // ══ GUEST: Scan + GATT Client ══
    private fun startGuest() {
        setStatus("جارٍ البحث عن المضيف...", "#F5C842")
        scanner = btAdapter.bluetoothLeScanner
        val filter = ScanFilter.Builder()
            .setServiceUuid(android.os.ParcelUuid(SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner?.startScan(listOf(filter), settings, scanCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            scanner?.stopScan(this)
            val device = result.device
            mainHandler.post {
                setStatus("تم العثور على المضيف، جارٍ الاتصال...", "#F5C842")
                connectToHost(device)
            }
        }
        override fun onScanFailed(errorCode: Int) {
            mainHandler.post { setStatus("فشل البحث (خطأ $errorCode)", "#ff5757") }
        }
    }

    private fun connectToHost(device: BluetoothDevice) {
        gattClient = device.connectGatt(this, false, gattClientCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattClientCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedDevice = gatt.device
                peerName = gatt.device.name ?: "مضيف"
                gatt.discoverServices()
                mainHandler.post { setStatus("متصل، جارٍ الإعداد...", "#F5C842") }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                mainHandler.post {
                    addSysMsg("انقطع الاتصال")
                    setStatus("انقطع الاتصال", "#ff5757")
                    enableInput(false)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val service = gatt.getService(SERVICE_UUID) ?: run {
                mainHandler.post { setStatus("لم يُعثر على خدمة المراسلة", "#ff5757") }; return
            }
            msgCharacteristic = service.getCharacteristic(MSG_CHAR_UUID)

            // Enable notifications
            gatt.setCharacteristicNotification(msgCharacteristic, true)
            val descriptor = msgCharacteristic?.getDescriptor(CCCD_UUID)
            descriptor?.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (descriptor != null) gatt.writeDescriptor(descriptor)

            mainHandler.post {
                tvPeerName.text = peerName
                setStatus("متصل ✓", "#22c984")
                addSysMsg("اتصلت بـ: $peerName")
                enableInput(true)
                // Send name
                sendRaw("__NAME__:$myName")
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic) {
            val msg = String(characteristic.value, Charsets.UTF_8)
            mainHandler.post { handleIncoming(msg) }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic, status: Int) {}
    }

    // ══ MESSAGING ══
    private fun sendRaw(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (isHost) {
            // Host: notify connected client
            val char = gattServer?.getService(SERVICE_UUID)?.getCharacteristic(MSG_CHAR_UUID) ?: return
            char.value = bytes
            connectedDevice?.let { gattServer?.notifyCharacteristicChanged(it, char, false) }
        } else {
            // Guest: write to host
            msgCharacteristic?.let { char ->
                char.value = bytes
                char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                gattClient?.writeCharacteristic(char)
            }
        }
    }

    private fun sendMessage() {
        val text = etMessage.text.toString().trim()
        if (text.isEmpty()) return
        sendRaw("__MSG__:$myName:$text")
        addMessage(text, true)
        etMessage.setText("")
    }

    private fun handleIncoming(raw: String) {
        when {
            raw.startsWith("__NAME__:") -> {
                peerName = raw.removePrefix("__NAME__:")
                tvPeerName.text = peerName
                addSysMsg("الطرف الآخر: $peerName")
                if (isHost) sendRaw("__NAME__:$myName")
            }
            raw.startsWith("__MSG__:") -> {
                val parts = raw.removePrefix("__MSG__:").split(":", limit = 2)
                if (parts.size == 2) addMessage(parts[1], false, parts[0])
            }
            else -> addMessage(raw, false)
        }
    }

    // ══ UI HELPERS ══
    private fun showChat() {
        screenSetup.visibility = android.view.View.GONE
        screenChat.visibility = android.view.View.VISIBLE
    }

    private fun setStatus(msg: String, colorHex: String) {
        tvStatus.text = msg
        try { tvStatus.setTextColor(android.graphics.Color.parseColor(colorHex)) } catch (_: Exception) {}
    }

    private fun enableInput(enabled: Boolean) {
        etMessage.isEnabled = enabled
        btnSend.isEnabled = enabled
    }

    private fun addMessage(text: String, isOut: Boolean, sender: String = "") {
        val ctx = this
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, 4, 0, 4)
            layoutParams = lp
            gravity = if (isOut) android.view.Gravity.END else android.view.Gravity.START
        }

        val bubble = TextView(ctx).apply {
            this.text = text
            textSize = 15f
            setTextColor(if (isOut) 0xFFFFFFFF.toInt() else getColor(R.color.text))
            setBackgroundColor(if (isOut) getColor(R.color.accent) else getColor(R.color.bg2))
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, (8 * resources.displayMetrics.density).toInt(),
                pad, (8 * resources.displayMetrics.density).toInt())
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.gravity = if (isOut) android.view.Gravity.END else android.view.Gravity.START
            val maxW = (resources.displayMetrics.widthPixels * 0.75).toInt()
            maxWidth = maxW
            layoutParams = lp
        }

        val time = java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val meta = TextView(ctx).apply {
            this.text = if (!isOut && sender.isNotEmpty()) "$sender · $time" else time
            textSize = 11f
            setTextColor(getColor(R.color.text3))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.gravity = if (isOut) android.view.Gravity.END else android.view.Gravity.START
            lp.topMargin = (2 * resources.displayMetrics.density).toInt()
            layoutParams = lp
        }

        row.addView(bubble)
        row.addView(meta)
        llMessages.addView(row)
        scrollMessages.post { scrollMessages.fullScroll(android.view.View.FOCUS_DOWN) }
    }

    private fun addSysMsg(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(getColor(R.color.text3))
            gravity = android.view.Gravity.CENTER
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, 8, 0, 8)
            layoutParams = lp
        }
        llMessages.addView(tv)
        scrollMessages.post { scrollMessages.fullScroll(android.view.View.FOCUS_DOWN) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ══ PERMISSIONS ══
    private fun requestPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms += listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        }
        val needed = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), PERM_REQ)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAdvertising()
        scanner?.stopScan(scanCallback)
        gattClient?.disconnect()
        gattClient?.close()
        gattServer?.close()
    }
}
