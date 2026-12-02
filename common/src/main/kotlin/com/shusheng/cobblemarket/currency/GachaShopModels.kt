package com.shusheng.cobblemarket.currency

import com.shusheng.cobblemarket.CobbleMarket
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtList

/**
 * **抽奖店的奖池模型**（2026-11-27/28，计划见 `docs/custom_shop_gacha_plan.md`）。
 *
 * 与普通购买 / 领取店共用 [CustomShop] 容器，但奖池不是小网格：
 * 服主自定义「稀有度档位」（数量 / 名称任意，如 普通 / 稀有 / 传说），每个档位有
 * - 精灵来源：**显式物种**（可带形态 / 单独权重 / 单独闪率）＋ **标签**（如 legendary，服务端实时展开）
 * - 物品来源：手动添加的物品列表
 * - 或两者（[GachaTierKind.BOTH]）
 * - 档位权重与**档位默认闪率**
 *
 * 另有**商店级禁止名单** [GachaBan]（所有精灵档共用，可按物种 + 形态精确排除）。
 *
 * ⚠ 存档铁律：全部是**新 NBT 键**（`gachaTiers` / `gachaBans`），旧档读不到 = 空；
 *   逐条 try/catch + warn，绝不整体抛异常。
 */

/** 档位类型（与商店「出售类型」同构：精灵 / 物品 / 两者） */
enum class GachaTierKind(val id: String) {
    POKEMON("pokemon"),
    ITEM("item"),
    BOTH("both");

    companion object {
        /** 存档宽松解析：认不出落 POKEMON（读取容错） */
        fun fromId(raw: String?): GachaTierKind =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: POKEMON

        /** 请求校验：非法值返回 null（调用方必须拒绝，防篡改） */
        fun fromRequest(raw: String?): GachaTierKind? =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() }
    }
}

/** 档位数量上限（与「+」新增分类的上限风格一致） */
const val MAX_GACHA_TIERS = 8
const val MAX_GACHA_TIER_NAME_LENGTH = 16

/**
 * 单个档位最多勾选的物种数。
 *
 * ⚠ 原为 64：「所有物种」全选（约 1000+ 只）会立刻撞线报「条目数量已达上限」（用户 2026-11-29 实测报）。
 * 这是**防伪造包 / 损坏数据的存档保护**，不是玩法限制 ⇒ 放到 4096（容得下全集 + 余量；
 * 「全物品」在大量模组服也可能摸到 2000+，2048 仍会撞）。
 * 配合同步提高的 [com.shusheng.cobblemarket.network.GachaTierNetwork] 的 SNBT 单条上限。
 */
const val MAX_GACHA_SPECIES_PICKS = 4096

/**
 * 每个档位最多勾选的标签数。
 *
 * ⚠ 之前是 8（偏保守）：不少服务器的标签候选有二十多个，勾到第 9 个就报「已达上限」（用户 2026-11-29 实测报）。
 * 这是**防伪造包 / 损坏数据的存档保护**，不是玩法限制 ⇒ 放到 64（与其它条目上限同档）。
 * 读端 `take(MAX_GACHA_LABELS)` 只增不改：旧档 ≤8 不受影响。
 */
const val MAX_GACHA_LABELS = 64

/** 单个档位最多勾选的物品数（同上：原 32，「所有物品」全选会撞线 ⇒ 放到 4096） */
const val MAX_GACHA_ITEMS = 4096
const val MAX_GACHA_BANS = 64

/** 物品禁止名单上限（itemId 列表；2026-11-28 与精灵禁止名单同档） */
const val MAX_GACHA_ITEM_BANS = 64
const val MAX_GACHA_ASPECTS = 32

/** 奖池筛选来源行上限（书签；行本身不存成员） */
const val MAX_GACHA_SOURCES = 32

/** 「所有物种」来源行的固定 id（同一筛选只允许一行；标签行 id = `label_<标签>`） */
const val GACHA_SOURCE_ALL_ID = "all_species"

/** 权重上限（防手滑输入天文数字；0 = 不参与） */
const val MAX_GACHA_WEIGHT = 100_000

/**
 * 档位模板 [ShopPokemonSpec] 的**占位物种**。
 *
 * 模板复用整条商品序列化（`writeShopEntryBody` / `readShopEntryBody`），而读端要求
 * pokemon spec 的 `species` 非空 ⇒ 存一个不会被使用的占位；抽取时用实际物种覆盖。
 */
const val GACHA_TEMPLATE_SPECIES = "__gacha_template__"

/**
 * 显式物种（精灵档）。
 *
 * [aspects] 空 = 该物种**默认形态**；非空 = 抽中生成该形态（如 `rayquaza + shadow` = 暗影烈空坐）。
 * [weight] null = 等概率；0 = 不参与。
 * [shinyChance] null = 用档位闪率；非空 = 单独覆盖。
 */
data class GachaSpeciesPick(
    val species: String,
    val aspects: List<String> = emptyList(),
    val weight: Int? = null,
    val shinyChance: Float? = null
)

/** 物品奖品（等概率；[weight] 0 = 不参与） */
data class GachaItemPick(
    val item: ShopItemSpec,
    val weight: Int = 1
)

/**
 * **奖池的筛选来源行**（2026-11-29 用户拍板）。
 *
 * 行只是「从哪个范围看奖池」的书签：[label] 空 = 所有物种行；非空 = 该标签的筛选行。
 * **成员不挂在行上** —— 奖池成员是全局的 [GachaTier.speciesPicks]（勾选态跨行共享）；
 * 删行 = 删除该范围内已选成员 + 移除该行。
 */
data class GachaSource(
    val id: String,
    val label: String = "",
)

/**
 * 一个稀有度档位。
 *
 * @param weight 档位权重（>0 才参与抽取；概率 = weight / 有效档位权重和）
 * @param shinyChance 档位默认闪光概率（0~1）；显式物种可用自己的 [GachaSpeciesPick.shinyChance] 覆盖
 * @param alphaChance 档位**头目概率**（0~1；2026-11-29 新增，与闪率同级的档位级设置）
 * @param speciesPicks 奖池成员（**全局唯一列表**；界面按 [sources] 筛选视图维护）
 * @param labels 旧版「整标签」字段（2026-11-29 起界面不再产生；读端迁移时展开进 [speciesPicks] 后清空）
 * @param sources 筛选来源行（书签；空 = 界面自动补「所有物种」行）
 * @param template 精灵生成模板（等级 / IV / 性格 / 球 …；species / aspects / shinyChance 抽取时覆盖）
 */
data class GachaTier(
    val id: String,
    val name: String,
    val kind: GachaTierKind = GachaTierKind.POKEMON,
    val weight: Int = 1,
    val shinyChance: Float = 0f,
    val speciesPicks: List<GachaSpeciesPick> = emptyList(),
    val labels: List<String> = emptyList(),
    val items: List<GachaItemPick> = emptyList(),
    val template: ShopPokemonSpec? = null,
    val sources: List<GachaSource> = emptyList(),
    // ⚠ 新字段一律追加在末尾（旧档读不到 = 默认值，见存档铁律）
    val alphaChance: Float = 0f,
    /**
     * **物品生成模板**（新 NBT 键 `itemTemplate`；2026-11-29 用户要求 —— 模板窗加分割线后的物品区）：
     * 抽中该档物品时按此生成（目前 = 数量范围）。null / 缺键 = 单件（1~1）。
     */
    val itemTemplate: GachaItemTemplate? = null,
    /**
     * **档位播报**（新 NBT 键 `announce`；2026-11-29 用户要求 —— 档位编辑窗的广播按钮）：
     * 打开后，抽到本档的**任何**奖品（精灵或物品，不论闪不闪）都在滚动停格时全服播报。
     * 缺键 = false（只有闪光播报照旧）。
     */
    val announce: Boolean = false,
    /**
     * **档位颜色**（新 NBT 键 `color`；2026-11-30 用户要求 —— 档位编辑窗广播按钮右侧的色盘）：
     * 0xRRGGBB，只替换奖池格子**九宫格内部区**（内缩 6px 的边框）的底色，
     * 边框 / 圆角 / 红色横幅全部保留。**0 = 不覆盖**（用弹窗底图原色），旧档缺键自动落 0。
     */
    val color: Int = 0
)

/**
 * 物品生成模板（档位级）：抽中物品时的**数量范围**。
 * 最终数量还会被物品自身的最大堆叠夹住（奖品回执只带一堆，超堆会拆分导致显示与实际不一致）。
 */
data class GachaItemTemplate(
    val minCount: Int = 1,
    val maxCount: Int = 1,
)

/**
 * 档位的**实际类型由内容自动决定**（2026-11-29 用户拍板）：
 * 编辑器里不再有「精灵 / 物品 / 两者」类型声明 —— 那两个按钮只是右栏的**编辑切换**；
 * 只选了精灵 = 精灵档、只选了物品 = 物品档、两类都有 = 两者档。
 * 空档位按 [GachaTierKind.POKEMON]（等待填充；引擎对空类会自然退化）。
 *
 * ⚠ 服务端保存时也走这里**覆盖**客户端传来的 kind（防伪包）；抽取引擎读 [GachaTier.kind] 不受影响。
 */
fun GachaTier.effectiveKind(): GachaTierKind = when {
    speciesPicks.isNotEmpty() && items.isNotEmpty() -> GachaTierKind.BOTH
    items.isNotEmpty() -> GachaTierKind.ITEM
    else -> GachaTierKind.POKEMON
}

/**
 * 商店级**禁止名单**（所有精灵档共用）。
 *
 * [aspects] 空 = 该物种所有形态都禁；非空 = 命中任一形态才禁
 * （例：`rayquaza + [shadow]` = 允许普通烈空坐、禁暗影烈空坐）。
 */
data class GachaBan(
    val species: String,
    val aspects: List<String> = emptyList()
)

// ── 序列化（读端逐条容错；与 CustomShopState 的读写是配对关系） ──
//
// ⚠ 这四个函数是 **public** 而不是 internal：客户端（client 源集，独立的编译单元）
//   也要用它们做 SNBT 缓存（`GachaTierCache`）。internal 在主源集外不可见。

fun writeGachaTier(tier: GachaTier): NbtCompound {
    val c = NbtCompound()
    c.putString("id", tier.id)
    c.putString("name", tier.name)
    c.putString("kind", tier.kind.id)
    c.putInt("weight", tier.weight.coerceIn(0, MAX_GACHA_WEIGHT))
    if (tier.shinyChance > 0f) c.putFloat("shinyChance", tier.shinyChance.coerceIn(0f, 1f))
    if (tier.alphaChance > 0f) c.putFloat("alphaChance", tier.alphaChance.coerceIn(0f, 1f))
    if (tier.labels.isNotEmpty()) putStringList(c, "labels", tier.labels)
    val picks = NbtList()
    tier.speciesPicks.forEach { p ->
        val pc = NbtCompound()
        pc.putString("species", p.species)
        if (p.aspects.isNotEmpty()) putStringList(pc, "aspects", p.aspects)
        p.weight?.let { pc.putInt("weight", it.coerceIn(0, MAX_GACHA_WEIGHT)) }
        p.shinyChance?.let { pc.putFloat("shinyChance", it.coerceIn(0f, 1f)) }
        picks.add(pc)
    }
    if (!picks.isEmpty()) c.put("speciesPicks", picks)
    val items = NbtList()
    tier.items.forEach { pick ->
        val ic = NbtCompound()
        ic.putInt("weight", pick.weight.coerceIn(0, MAX_GACHA_WEIGHT))
        // 复用商品序列化（kind=item + 物品规格）；读端用 readShopEntryBody 取回
        writeShopEntryBody(ic, ShopEntry(ShopEntry.KIND_ITEM, price = 0L, item = pick.item))
        items.add(ic)
    }
    if (!items.isEmpty()) c.put("items", items)
    tier.template?.let { t ->
        val tc = NbtCompound()
        writeShopEntryBody(
            tc,
            ShopEntry(
                ShopEntry.KIND_POKEMON, price = 0L,
                pokemon = t.copy(species = GACHA_TEMPLATE_SPECIES)
            )
        )
        c.put("template", tc)
    }
    // 档位播报（新键；默认 false 不写省空间，旧档缺键 = 不播报）
    if (tier.announce) c.putBoolean("announce", true)
    // 档位颜色（新键；0 = 不覆盖 = 不写省空间，旧档缺键照旧）
    if (tier.color != 0) c.putInt("color", tier.color and 0xFFFFFF)
    // 物品生成模板（新键；默认 1~1 = 不写省空间，旧档缺键 = null = 单件）
    tier.itemTemplate?.let { tpl ->
        val lo = tpl.minCount.coerceIn(1, 64)
        val hi = tpl.maxCount.coerceIn(lo, 64)
        if (lo > 1 || hi > 1) {
            val tc = NbtCompound()
            tc.putInt("minCount", lo)
            tc.putInt("maxCount", hi)
            c.put("itemTemplate", tc)
        }
    }
    val sources = NbtList()
    tier.sources.take(MAX_GACHA_SOURCES).forEach { s ->
        val sc = NbtCompound()
        sc.putString("id", s.id)
        if (s.label.isNotEmpty()) sc.putString("label", s.label)
        sources.add(sc)
    }
    if (!sources.isEmpty()) c.put("sources", sources)
    return c
}

/** 读一个档位；返回 null = 这条坏了（调用方 warn 后跳过，绝不整体抛异常） */
fun readGachaTier(c: NbtCompound): GachaTier? {
    val id = c.getString("id").trim()
    val name = c.getString("name").trim().take(MAX_GACHA_TIER_NAME_LENGTH).replace("§", "")
    if (id.isEmpty() || name.isEmpty()) {
        CobbleMarket.LOGGER.warn("Skipping corrupted gacha tier: empty id/name")
        return null
    }
    val picks = ArrayList<GachaSpeciesPick>()
    if (c.contains("speciesPicks")) {
        c.getList("speciesPicks", NbtList.COMPOUND_TYPE.toInt()).forEach { el ->
            try {
                val pc = el as NbtCompound
                val species = pc.getString("species").trim()
                if (species.isEmpty()) return@forEach
                picks.add(
                    GachaSpeciesPick(
                        species = species,
                        aspects = readStringList(pc, "aspects").take(MAX_GACHA_ASPECTS),
                        weight = if (pc.contains("weight")) {
                            pc.getInt("weight").coerceIn(0, MAX_GACHA_WEIGHT)
                        } else null,
                        shinyChance = if (pc.contains("shinyChance")) {
                            pc.getFloat("shinyChance").coerceIn(0f, 1f)
                        } else null
                    )
                )
            } catch (e: Exception) {
                CobbleMarket.LOGGER.warn("Skipping corrupted gacha species pick: {}", e.message)
            }
        }
    }
    val items = ArrayList<GachaItemPick>()
    if (c.contains("items")) {
        c.getList("items", NbtList.COMPOUND_TYPE.toInt()).forEach { el ->
            try {
                val ic = el as NbtCompound
                val weight = if (ic.contains("weight")) {
                    ic.getInt("weight").coerceIn(0, MAX_GACHA_WEIGHT)
                } else 1
                val body = readShopEntryBody(ic) ?: return@forEach
                body.item?.let { items.add(GachaItemPick(it, weight)) }
            } catch (e: Exception) {
                CobbleMarket.LOGGER.warn("Skipping corrupted gacha item: {}", e.message)
            }
        }
    }
    val template = if (c.contains("template")) {
        try {
            readShopEntryBody(c.getCompound("template"))?.pokemon
        } catch (e: Exception) {
            CobbleMarket.LOGGER.warn("Skipping corrupted gacha template: {}", e.message)
            null
        }
    } else null
    // 物品生成模板（新键；缺键 = null = 单件；坏值按默认跳过，绝不整体抛）
    val itemTemplate = if (c.contains("itemTemplate")) {
        try {
            val tc = c.getCompound("itemTemplate")
            val lo = if (tc.contains("minCount")) tc.getInt("minCount").coerceIn(1, 64) else 1
            val hi = (if (tc.contains("maxCount")) tc.getInt("maxCount").coerceIn(1, 64) else lo)
                .coerceAtLeast(lo)
            GachaItemTemplate(lo, hi)
        } catch (e: Exception) {
            CobbleMarket.LOGGER.warn("Skipping corrupted gacha item template: {}", e.message)
            null
        }
    } else null
    // ── 筛选来源行（2026-11-29）──
    val sources = ArrayList<GachaSource>()
    if (c.contains("sources")) {
        c.getList("sources", NbtList.COMPOUND_TYPE.toInt()).forEach { el ->
            try {
                val sc = el as NbtCompound
                val sid = sc.getString("id").trim()
                if (sid.isEmpty()) return@forEach
                val label = if (sc.contains("label")) sc.getString("label").trim().take(64) else ""
                sources.add(GachaSource(sid, label))
            } catch (e: Exception) {
                CobbleMarket.LOGGER.warn("Skipping corrupted gacha source: {}", e.message)
            }
        }
    }
    var labelsOut = readStringList(c, "labels").take(MAX_GACHA_LABELS)
    var picksOut = picks.take(MAX_GACHA_SPECIES_PICKS)
    if (sources.isEmpty() && (picksOut.isNotEmpty() || labelsOut.isNotEmpty())) {
        // 旧档迁移（2026-11-29 前保存）：补行书签；旧「整标签」字段展开成显式成员快照后清空
        sources.add(GachaSource(GACHA_SOURCE_ALL_ID))
        val expanded = ArrayList<GachaSpeciesPick>()
        labelsOut.forEach { label ->
            sources.add(GachaSource("label_$label", label))
            try {
                com.cobblemon.mod.common.api.pokemon.PokemonSpecies.species
                    .filter { label in it.labels }
                    .forEach { s -> expanded.add(GachaSpeciesPick(s.resourceIdentifier.toString())) }
            } catch (e: Exception) {
                CobbleMarket.LOGGER.warn("Failed expanding legacy gacha label {}: {}", label, e.message)
            }
        }
        picksOut = (picksOut + expanded)
            .distinctBy { it.species + "|" + it.aspects.joinToString(",") }
            .take(MAX_GACHA_SPECIES_PICKS)
        labelsOut = emptyList()
    }
    return GachaTier(
        id = id,
        name = name,
        kind = GachaTierKind.fromId(if (c.contains("kind")) c.getString("kind") else null),
        weight = if (c.contains("weight")) c.getInt("weight").coerceIn(0, MAX_GACHA_WEIGHT) else 1,
        shinyChance = if (c.contains("shinyChance")) c.getFloat("shinyChance").coerceIn(0f, 1f) else 0f,
        speciesPicks = picksOut,
        labels = labelsOut,
        items = items.take(MAX_GACHA_ITEMS),
        template = template,
        sources = sources.take(MAX_GACHA_SOURCES),
        alphaChance = if (c.contains("alphaChance")) c.getFloat("alphaChance").coerceIn(0f, 1f) else 0f,
        itemTemplate = itemTemplate,
        announce = c.contains("announce") && c.getBoolean("announce"),
        // 档位颜色（新键；缺键 = 0 = 不覆盖；只取低 24 位，坏值最差也是「没设颜色」）
        color = if (c.contains("color")) c.getInt("color") and 0xFFFFFF else 0
    )
}

fun writeGachaBan(ban: GachaBan): NbtCompound {
    val c = NbtCompound()
    c.putString("species", ban.species)
    if (ban.aspects.isNotEmpty()) putStringList(c, "aspects", ban.aspects)
    return c
}

/** 读一条禁止项；返回 null = 物种为空（坏条目，调用方跳过） */
fun readGachaBan(c: NbtCompound): GachaBan? {
    val species = c.getString("species").trim()
    if (species.isEmpty()) return null
    return GachaBan(species, readStringList(c, "aspects").take(MAX_GACHA_ASPECTS))
}
