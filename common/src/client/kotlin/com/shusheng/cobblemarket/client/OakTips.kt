package com.shusheng.cobblemarket.client

import com.google.gson.JsonParser
import net.minecraft.resource.ResourceManager
import net.minecraft.util.Identifier

/**
 * **按语言加载的随机提示**（2026-09 大木博士知识点 → 2026-11-24 抽成通用类）。
 *
 * 从 `assets/cobblemarket/<目录>/<语言>.json` 读一个字符串数组，
 * [load] 按当前语言缓存（语言没变不重复读），[randomTip] 随机抽一句。
 * 调用方每次新建界面时调一次 [load] + 抽一句；resize 重建走 init 但成员已缓存，不会换句。
 *
 * - [OakTips]：入口界面大木博士气泡的知识点（`oak_tips/`）
 * - [PhotoTips]：照片编辑器的绘画技巧提示（`photo_tips/`）
 */
class JsonTips(private val directory: String) {

    private var tips: List<String> = emptyList()
    private var loadedLang: String? = null

    /** 语言未变时跳过重复读取（界面每次 init 都会调用，避免重复 IO） */
    fun load(manager: ResourceManager, language: String) {
        if (loadedLang == language) return
        loadedLang = language
        tips = read(manager, language) ?: read(manager, "en_us") ?: emptyList()
    }

    private fun read(manager: ResourceManager, lang: String): List<String>? {
        val id = Identifier.of("cobblemarket", "$directory/$lang.json")
        return try {
            manager.getResource(id).get().inputStream.use { stream ->
                JsonParser.parseString(stream.readBytes().toString(Charsets.UTF_8)).asJsonArray
                    .map { it.asString }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** 随机抽一句；内容为空（资源缺失 / 解析失败）返回 null，调用方跳过渲染 */
    fun randomTip(): String? = if (tips.isEmpty()) null else tips.random()

    /** 全部提示（照片编辑器按可用宽度筛掉放不下的长句时用） */
    fun all(): List<String> = tips
}

/** 入口界面大木博士气泡里的知识点 */
val OakTips = JsonTips("oak_tips")

/** 照片编辑器左下角的绘画技巧提示 */
val PhotoTips = JsonTips("photo_tips")
