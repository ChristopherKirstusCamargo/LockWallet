package com.lockwallet.data.backup

/** In-memory provider used to test the coordinator protocol. */
internal class FakeStorage : CloudBackupStorage {
    override val descriptor = CloudProviders.GOOGLE_DRIVE
    val objects = LinkedHashMap<String, Pair<BackupObjectName, ByteArray>>()
    var nextId = 1
    var failCreate: ArrayDeque<CloudBackupException> = ArrayDeque()
    var failDownload: ArrayDeque<CloudBackupException> = ArrayDeque()
    var corruptDownload = false
    var createCalls = 0
    var deleteCalls = 0

    override fun account(token: AccessToken) = CloudAccount(descriptor.id, "Conta", null, null)

    override fun list(token: AccessToken): List<RemoteBackup> =
        objects.map { (id, v) -> RemoteBackup(descriptor.id, id, v.first, v.second.size, null) }

    override fun create(token: AccessToken, name: BackupObjectName, blob: EncryptedBackupBlob): RemoteBackup {
        createCalls++
        failCreate.removeFirstOrNull()?.let { throw it }
        check(objects.values.none { it.first == name }) { "overwrite attempted" }
        val id = "id${nextId++}"
        objects[id] = name to blob.bytes()
        return RemoteBackup(descriptor.id, id, name, blob.size, null)
    }

    override fun download(token: AccessToken, backup: RemoteBackup): EncryptedBackupBlob {
        failDownload.removeFirstOrNull()?.let { throw it }
        val b = objects[backup.remoteId]?.second?.copyOf() ?: throw CloudBackupException(CloudBackupError.NOT_FOUND, 404)
        if (corruptDownload) b[b.size - 1] = (b[b.size - 1] + 1).toByte()
        return EncryptedBackupBlob.of(b)
    }

    override fun delete(token: AccessToken, backup: RemoteBackup) {
        deleteCalls++
        objects.remove(backup.remoteId) ?: throw CloudBackupException(CloudBackupError.NOT_FOUND, 404)
    }
}

internal class FakeClock(var now: Long = 0) : BackupClock {
    val sleeps = mutableListOf<Long>()
    override fun nowMs() = now
    override fun sleep(ms: Long) { sleeps += ms; now += ms }
}

internal fun lwrpV2(size: Int = 126, fill: Int = 7): ByteArray =
    ByteArray(size) { fill.toByte() }.also { b -> byteArrayOf(0x4C, 0x57, 0x52, 0x50, 0x02).copyInto(b) }
