package com.shusheng.cobblemarket.util

import com.cobblemon.mod.common.pokemon.Pokemon

/**
 * **Fusionmon** 融合精灵兼容（不依赖该模组本体）—— 参考其源码：https://github.com/arnime99/fusionmon
 *
 * Fusionmon 给每只融合精灵打上 Cobblemon aspect [FUSION_ASPECT]
 * （com.arnau.fusionmon.fusion.FusionAspects.FUSION），数据存在 persistentData 的 [PERSISTENT_KEY] 键
 * （FusionData.KEY）。CobbleMarket 本来就把每只上架 / 拍卖 / 求购 / 展示精灵的 aspects 发给客户端，
 * 所以客户端就地判定即可：
 *
 * - 服务端装了 Fusionmon → 融合精灵带 aspect → 画徽章 / 名字旁 ∞
 * - 没装 Fusionmon → aspect 永远不会出现 → 什么都不变
 * - **客户端不需要装 Fusionmon**（徽章贴图随 CobbleMarket 自带）
 *
 * ⚠ 这两个字符串是 Fusionmon 的内部约定（对照 fusionmon-0.2.3-beta 核对）—— 它大版本更新时复查一眼。
 */
object FusionmonCompat {
    const val FUSION_ASPECT = "fusionmon-fusion"
    const val PERSISTENT_KEY = "fusionmon"

    /** 名字旁的融合标识符号（∞）与颜色（淡紫） */
    const val SYMBOL = "∞"
    const val COLOR = 0xC89BFF

    fun isFusion(aspects: Collection<String>): Boolean = FUSION_ASPECT in aspects

    /** 逗号分隔的 aspects 原始串（拍卖 / 求购 / 管理端的 extraData["aspects"]） */
    fun isFusionRaw(rawAspects: String?): Boolean =
        !rawAspects.isNullOrEmpty() && rawAspects.split(",").any { it.trim() == FUSION_ASPECT }

    /** 活精灵（服务端）：aspect 判定；兜底看 persistentData 的 fusionmon 键 */
    fun isFusion(pokemon: Pokemon): Boolean =
        FUSION_ASPECT in pokemon.aspects ||
            runCatching { pokemon.persistentData.contains(PERSISTENT_KEY) }.getOrDefault(false)
}
