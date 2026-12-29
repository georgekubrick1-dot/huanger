package ai.xianhuang.agent.memory

import android.security.keystore.UserNotAuthenticatedException
import ai.xianhuang.agent.core.memory.CandidatePersistence
import ai.xianhuang.agent.core.memory.MemoryCandidate
import ai.xianhuang.agent.settings.KeyCipher
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStoreException
import java.security.ProviderException

/**
 * 只说过一次的要求([ai.xianhuang.agent.core.memory.MemoryCandidates])加密存在 `memory/candidates.bin`,和记忆同一把钥匙;
 * 在 `files/memory` 下,随账号封存、随「全部清除」删掉。只在本机,不上云、不进提示词。
 * 解不开或内容坏了:删掉从空开始(丢了只是少认出一次「说第二遍」,不值得另存)。
 */
class CandidateFile(private val file: File, private val cipher: KeyCipher) : CandidatePersistence {
    private val codec = ListSerializer(MemoryCandidate.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized override fun load(): List<MemoryCandidate> {
        if (!file.exists()) return emptyList()
        val bytes = file.readBytes()
        return try {
            json.decodeFromString(codec, cipher.decrypt(bytes).toString(Charsets.UTF_8))
        } catch (e: Exception) {
            // 密钥库一时不可用不等于文件坏了:抛出,这次当空的用、不写,下次再读
            if (e is UserNotAuthenticatedException || e is KeyStoreException || e is ProviderException) throw e
            file.delete()
            emptyList()
        }
    }

    @Synchronized override fun save(items: List<MemoryCandidate>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val bytes = cipher.encrypt(json.encodeToString(codec, items).toByteArray(Charsets.UTF_8))
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
