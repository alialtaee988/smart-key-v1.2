package com.altaee.smartkey

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** حالة السيارة كما يرسلها العقل */
data class CarStatus(
    val state: Int = 0,          // 0=OFF 1=ACC 2=ON 3=سلف
    val doorsLocked: Boolean = true,
    val authorized: Boolean = false,
    val engine: Boolean = false,
    val brake: Boolean = false,
    val rssi: Int? = null,       // قوة الإشارة الحالية dBm
    val nearRssi: Int? = null,   // مسافة الفتح المحفوظة
    val auto: Boolean = false,   // الفتح والقفل التلقائي
    val farRssi: Int? = null,    // مسافة القفل
    val lockWait: Int? = null    // ثواني الانتظار قبل القفل
)

enum class Conn { BT_OFF, SCANNING, CONNECTING, PAIRING, CONNECTED }

data class UiState(
    val conn: Conn = Conn.SCANNING,
    val status: CarStatus? = null
)

@SuppressLint("MissingPermission")
class BleManager(private val ctx: Context) {

    companion object {
        val SERVICE: UUID = UUID.fromString("4fafc201-1fb5-459e-8fcc-c5c9c331914b")
        val CMD: UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a8")
        val STATUS: UUID = UUID.fromString("1c95d5e3-d8f7-413a-bf3d-7a2e5d7be87e")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val CMD_UNLOCK = 1
        const val CMD_LOCK = 2
        const val CMD_START = 3
        const val CMD_STATUS = 4
        const val CMD_CALIB = 5
        const val CMD_AUTO_ON = 6
        const val CMD_AUTO_OFF = 7
        const val CMD_SET_NEAR = 8
        const val CMD_SET_FAR = 9
        const val CMD_SET_WAIT = 10
        const val CMD_CALIB_FAR = 11
    }

    private val adapter: BluetoothAdapter? =
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null
    private var scanning = false
    private var running = false
    private var readRetries = 0
    private var notifyOk = false
    private var cccdTries = 0

    fun isBluetoothOn(): Boolean = adapter?.isEnabled == true

    fun start() {
        if (running) return
        running = true
        connectOrScan()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        cmdChar = null
        statusChar = null
    }

    private fun setConn(c: Conn) {
        _ui.value = _ui.value.copy(conn = c)
    }

    private fun connectOrScan() {
        if (!running) return
        val a = adapter
        if (a == null || !a.isEnabled) {
            setConn(Conn.BT_OFF)
            main.postDelayed({ connectOrScan() }, 2000)
            return
        }
        if (gatt != null) return
        startScan()
    }

    // ---------------- البحث عن العقل ----------------
    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!scanning) return
            stopScan()
            connect(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            main.postDelayed({ connectOrScan() }, 3000)
        }
    }

    private fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: run {
            main.postDelayed({ connectOrScan() }, 2000); return
        }
        if (scanning) return
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, scanCb)
            scanning = true
            setConn(Conn.SCANNING)
            // إذا ما لگاه خلال 15 ثانية يعيد البحث
            main.postDelayed({
                if (scanning) { stopScan(); connectOrScan() }
            }, 15000)
        } catch (e: Exception) {
            main.postDelayed({ connectOrScan() }, 3000)
        }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try { adapter?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Exception) {}
    }

    // ---------------- الاتصال ----------------
    private fun connect(device: BluetoothDevice) {
        setConn(Conn.CONNECTING)
        readRetries = 0
        notifyOk = false
        cccdTries = 0
        gatt = device.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { g.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                main.post {
                    g.close()
                    if (gatt == g) gatt = null
                    cmdChar = null
                    statusChar = null
                    if (running) {
                        setConn(Conn.SCANNING)
                        main.postDelayed({ connectOrScan() }, 1500)
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                val svc = g.getService(SERVICE)
                if (svc == null) { g.disconnect(); return@post }
                cmdChar = svc.getCharacteristic(CMD)
                val st = svc.getCharacteristic(STATUS)
                statusChar = st
                if (st == null) { g.disconnect(); return@post }
                g.setCharacteristicNotification(st, true)
                val d = st.getDescriptor(CCCD)
                if (d != null) writeDescriptor(g, d) else readStatus()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (status == BluetoothGatt.GATT_SUCCESS) notifyOk = true
                readStatus()
            }
        }

        // أندرويد 13 وما فوق
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            main.post { handleRead(g, value, status) }
        }

        // أندرويد 12 وما تحت
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val v = c.value ?: ByteArray(0)
            main.post { handleRead(g, v, status) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            main.post { parse(value) }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value ?: ByteArray(0)
            main.post { parse(v) }
        }
    }

    private fun handleRead(g: BluetoothGatt, value: ByteArray, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            readRetries = 0
            parse(value)
            setConn(Conn.CONNECTED)
            // بعد الربط: نتأكد إن التحديثات المباشرة شغالة، وإذا لا نعيد تفعيلها
            if (!notifyOk && cccdTries++ < 3) {
                val d = statusChar?.getDescriptor(CCCD)
                if (d != null) writeDescriptor(g, d)
            } else if (!notifyOk) {
                main.postDelayed({ if (gatt == g) readStatus() }, 2000)
            }
        } else {
            // العقل يطلب الربط: أندرويد يطلع نافذة الرمز، ونعيد المحاولة لحد ما تدخّله
            setConn(Conn.PAIRING)
            if (readRetries++ < 20) {
                main.postDelayed({ if (gatt == g) readStatus() }, 3000)
            } else {
                g.disconnect()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor) {
        val v = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, v)
        } else {
            d.value = v
            g.writeDescriptor(d)
        }
    }

    private fun readStatus() {
        val g = gatt ?: return
        val c = statusChar ?: return
        g.readCharacteristic(c)
    }

    private fun parse(b: ByteArray) {
        if (b.size < 6) return
        val s = CarStatus(
            state = b[1].toInt(),
            doorsLocked = b[2].toInt() == 1,
            authorized = b[3].toInt() == 1,
            engine = b[4].toInt() == 1,
            brake = b[5].toInt() == 1,
            rssi = if (b.size >= 9 && b[6].toInt() != -127) b[6].toInt() else null,
            nearRssi = if (b.size >= 9) b[7].toInt() else null,
            auto = b.size >= 9 && b[8].toInt() == 1,
            farRssi = if (b.size >= 11) b[9].toInt() else null,
            lockWait = if (b.size >= 11) (b[10].toInt() and 0xFF) else null
        )
        _ui.value = _ui.value.copy(status = s, conn = Conn.CONNECTED)
    }

    /** يرسل أمر للعقل. يرجع false إذا ماكو اتصال */
    @Suppress("DEPRECATION")
    fun send(cmd: Int): Boolean = sendBytes(byteArrayOf(cmd.toByte()))

    /** أمر ويا قيمة (مثل مسافة الفتح أو ثواني الانتظار) */
    fun send(cmd: Int, arg: Int): Boolean = sendBytes(byteArrayOf(cmd.toByte(), arg.toByte()))

    private fun sendBytes(data: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = cmdChar ?: return false
        if (_ui.value.conn != Conn.CONNECTED) return false
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == 0
        } else {
            c.value = data
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            g.writeCharacteristic(c)
        }
    }
}

/** نسخة وحدة من الاتصال يشاركها التطبيق والخدمة اللي تشتغل بالخلفية */
object BleHolder {
    @Volatile private var instance: BleManager? = null
    fun get(ctx: Context): BleManager =
        instance ?: synchronized(this) {
            instance ?: BleManager(ctx.applicationContext).also { instance = it }
        }
}
