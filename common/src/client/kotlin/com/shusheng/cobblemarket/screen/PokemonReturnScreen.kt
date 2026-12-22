package com.shusheng.cobblemarket.screen

import com.shusheng.cobblemarket.util.MoveText
import com.shusheng.cobblemarket.util.StatNames
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies
import net.minecraft.registry.Registries
import com.cobblemon.mod.common.client.render.models.blockbench.FloatingState
import com.cobblemon.mod.common.pokemon.RenderablePokemon
import com.shusheng.cobblemarket.client.heldIconStack
import com.shusheng.cobblemarket.client.LoadState
import com.shusheng.cobblemarket.client.heldIconStackForModel
import com.shusheng.cobblemarket.client.icon.IconCryClick
import com.shusheng.cobblemarket.client.icon.IconRegistry
import com.shusheng.cobblemarket.client.icon.PokemonHoverPreview
import com.shusheng.cobblemarket.client.icon.PokemonIconData
import com.shusheng.cobblemarket.client.icon.PokemonIconRenderer
import com.shusheng.cobblemarket.network.ClaimPokemonReturnPayload
import com.shusheng.cobblemarket.network.MarketResultPayload
import com.shusheng.cobblemarket.network.PokemonPreview
import com.shusheng.cobblemarket.network.PokemonReturnDataPayload
import com.shusheng.cobblemarket.network.RequestPokemonReturnPayload
import com.shusheng.cobblemarket.platform.sendToServer
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.gui.screen.Screen
import net.minecraft.item.ItemStack
import net.minecraft.text.Text
import net.minecraft.util.Formatting
import net.minecraft.util.Identifier
import java.util.UUID

class PokemonReturnScreen : Screen(Text.translatable("cobblemarket.return.title")) {

    private val panelWidth = 296
    private val iconSize = 20
    private val rowHeight = 24

    private var pokemon = listOf<PokemonPreview>()
    /** 首包状态：回来前显示「加载中…」，回来后才允许显示「没有待领取的精灵」 */
    private val loadState = LoadState()
    private var hoveredRow = -1
    private var currentPage = 1
    private var totalPages = 1
    private var prevButton: NineSliceButton? = null
    private var nextButton: NineSliceButton? = null
    private var claimButton: NineSliceButton? = null

    private val iconData = mutableMapOf<Int, PokemonIconData>()

    private fun getListStartY() = 48
    private fun maxVisible() = maxOf(0, (height - getListStartY() - 72) / rowHeight)

    // 协议分页：服务端按请求的 pageSize 切片，本地只做防溢出截断
    private fun pageItems(): List<PokemonPreview> = pokemon.take(maxOf(0, maxVisible()))

    private fun requestData(resetPending: Boolean = true) {
        lastListRequestAt = System.currentTimeMillis()
        if (resetPending) pendingPage = 0 // 非翻页路径（领取后刷新、拍卖结算等）取消未发出的翻页目标
        val size = minOf(maxVisible(), 30).coerceAtLeast(1)
        sendToServer(RequestPokemonReturnPayload(currentPage, size))
    }

    /** 拍卖结算完成事件：刷新列表（货已进待取回，不用重开界面） */
    fun onAuctionSettled() {
        requestData()
    }

    // 翻页请求在途标志：响应到达前不重复发请求
    private var pageRequestInFlight = false

    // 最近一次列表请求发送时间：补发节奏与服务端节流窗口（request_pokemon_return 500ms）对齐，
    // 窗口内不发——请求若被服务端静默丢弃则无响应，inFlight 会永久卡死按钮
    private var lastListRequestAt = 0L

    // 待翻页目标：点击立即更新页码并把目标页记到这里，tick 在窗口允许时补发请求。
    // 连点合并到最终目标页（中间页不发），点击永远有立即反馈，且请求永不撞节流窗口
    private var pendingPage = 0

    private fun updatePageButtons() {
        prevButton?.active = currentPage > 1
        nextButton?.active = currentPage < totalPages
        // 边界时直接隐藏（2026-10-25 用户要求；置灰逻辑不变）
        prevButton?.visible = currentPage > 1
        nextButton?.visible = currentPage < totalPages
    }

    // 兜底 + 补发：1s 未收到响应强制复位 inFlight（防锁灰）；窗口允许且无在途时补发翻页目标
    override fun tick() {
        if (pageRequestInFlight && System.currentTimeMillis() - lastListRequestAt > 1000) {
            pageRequestInFlight = false
        }
        // 目标保留到响应确认，请求被丢弃时兜底复位后自动重试
        if (!pageRequestInFlight && pendingPage != 0 && System.currentTimeMillis() - lastListRequestAt >= PAGE_CLICK_INTERVAL_MS) {
            currentPage = pendingPage.coerceIn(1, maxOf(1, totalPages))
            pageRequestInFlight = true
            updatePageButtons()
            requestData(resetPending = false)
        }
    }

    private fun prevPage() {
        if (currentPage <= 1) return
        currentPage--
        pendingPage = currentPage
        updatePageButtons()
    }
    private fun nextPage() {
        if (currentPage >= totalPages) return
        currentPage++
        pendingPage = currentPage
        updatePageButtons()
    }

    // 物种显示名缓存：species 字段是翻译 key，客户端本地翻译（随客户端语言），
    // 翻译缺失时 fallback 到资源名（照搬上架界面的处理）
    private val speciesNameCache = mutableMapOf<String, String>()
    private fun speciesDisplay(p: PokemonPreview): String =
        speciesNameCache.getOrPut(p.species) {
            val t = Text.translatable(p.species).string
            if (t == p.species) p.speciesName else t
        }

    private fun buildIconCache() {
        iconData.clear()
        pokemon.forEachIndexed { i, p ->
            val id = Identifier.tryParse(p.speciesId) ?: return@forEachIndexed
            val species = PokemonSpecies.getByIdentifier(id) ?: return@forEachIndexed
            // ⚠ 必须用数据里的**完整 aspects**（含地区 / 特殊形态），不能只补 shiny：
            //   此前只加了 shiny ⇒ 退回的「阿罗拉六尾」等形态一律按**默认形态**渲染
            //   （2026-10-17 用户报，1.2.1 起就有、1.3.x 同样中招）。照市场 / 拍卖创建那几处的写法
            val aspects = p.aspects.toMutableSet()
            // 兜底：极老的数据 aspects 可能为空，至少别把闪光弄丢（重复 add 无害）
            if (p.shiny) aspects.add("shiny")
            // 携带物同时喂给模型（Cobblemon 会渲染在手上/嘴上）与行内小图标
            val held = heldIconStack(p.heldItemId, p.heldItemNbt)
            iconData[i] = PokemonIconData(
                renderable = RenderablePokemon(species, aspects, heldIconStackForModel(p.heldItemVisible, p.heldItemId, p.heldItemNbt)),
                state = FloatingState(),
                ballStack = Identifier.tryParse(p.ball.removePrefix("item.").replaceFirst(".", ":"))?.let { ItemStack(Registries.ITEM.get(it)) },
                heldStack = held
            )
        }
    }

    /** 携带物栈（空气视为无）；缓存供行渲染每帧复用 */
    override fun init() {
        super.init()
        val leftX = width / 2 - panelWidth / 2

        addDrawableChild(NineSliceButton(
            leftX + panelWidth - 50, 13, 50, 16,
            Text.literal(""),
            { client?.setScreen(MarketScreen()) },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/back.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.back")
        ))

        // 按钮放在底部分割线（listBottom+4）与背景底边（height-32）之间居中（照精灵市场分页按钮布局）
        val listBottom = getListStartY() + maxVisible() * rowHeight
        val btnY = (listBottom + 5 + (height - 32)) / 2 - 10 - 5
        prevButton = NineSliceButton(
            leftX, btnY, 80, 20,
            Text.literal(""),
            { prevPage() },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/previous.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.prev")
        )
        addDrawableChild(prevButton)
        updatePageButtons()
        claimButton = NineSliceButton(width / 2 - 50, btnY, 100, 20, Text.translatable("cobblemarket.return.claim"), { claimAll() })
        addDrawableChild(claimButton)
        nextButton = NineSliceButton(
            leftX + panelWidth - 80, btnY, 80, 20,
            Text.literal(""),
            { nextPage() },
            iconLeft = Identifier.of("cobblemarket", "textures/gui/button/next.png"),
            iconTexW = 48, iconTexH = 48, iconScale = 0.25f,
            tooltip = Text.translatable("cobblemarket.gui.next")
        )
        addDrawableChild(nextButton)

        requestData()
    }

    private fun claimAll() {
        sendToServer(ClaimPokemonReturnPayload())
    }

    fun onReturnData(payload: PokemonReturnDataPayload) {
        pageRequestInFlight = false
        pokemon = payload.pokemon
        totalPages = payload.totalPages
        when {
            pendingPage == 0 -> currentPage = payload.currentPage
            // 目标页已到达（或被服务端 clamp 出界）：确认，清目标
            payload.currentPage == pendingPage || pendingPage > payload.totalPages -> {
                pendingPage = 0
                currentPage = payload.currentPage
            }
            // 目标未达（罕见）：保留目标由 tick 继续重试，页码维持乐观值
            else -> {}
        }
        updatePageButtons()
        loadState.markLoaded()
        tooltipCacheKey = null
        buildIconCache()
    }

    fun onMarketResult(payload: MarketResultPayload) {
        client?.player?.sendMessage(payload.message.copy().formatted(if (payload.success) Formatting.GREEN else Formatting.RED), false)
        currentPage = 1
        requestData()
    }

    private fun typeColor(typeKey: String): Int = when (typeKey.substringAfterLast(".").lowercase()) {
        "normal" -> 0xAAAA99; "fire" -> 0xFF4422; "water" -> 0x3399FF
        "electric" -> 0xFFCC33; "grass" -> 0x77CC55; "ice" -> 0x66CCFF
        "fighting" -> 0xBB5544; "poison" -> 0xAA5599; "ground" -> 0xDDBB55
        "flying" -> 0x8899FF; "psychic" -> 0xFF5599; "bug" -> 0xAABB22
        "rock" -> 0xBBAA66; "ghost" -> 0x6666BB; "dragon" -> 0x7766EE
        "dark" -> 0x775544; "steel" -> 0xAAAABB; "fairy" -> 0xFFAAFF
        else -> 0xFFFFFF
    }

    override fun renderBackground(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        IconRegistry.beginFrame(mouseX, mouseY)
        MarketPanelBackground.draw(context, width, height)

        val leftX = width / 2 - panelWidth / 2
        val startY = getListStartY()
        val visible = pageItems()

        hoveredRow = -1
        if (mouseX in leftX..(leftX + panelWidth) && mouseY >= startY) {
            val row = (mouseY - startY) / rowHeight
            if (row in visible.indices) hoveredRow = row
        }

        visible.forEachIndexed { i, _ ->
            val rowY = startY + i * rowHeight
            val rowState = if (i == hoveredRow) 1 else 0
            drawNineSlice(context, ROW_BACKGROUND_TEXTURE, leftX, rowY, panelWidth, rowHeight, rowState, ROW_BACKGROUND_TEX_H)
        }
    }

    override fun render(context: DrawContext, mouseX: Int, mouseY: Int, delta: Float) {
        super.render(context, mouseX, mouseY, delta)

        val centerX = width / 2
        val leftX = centerX - panelWidth / 2

        context.drawCenteredTextWithShadow(textRenderer,
            Text.translatable("cobblemarket.return.title").formatted(Formatting.GOLD),
            centerX, 20, 0xFFFFFF)

        val tp = totalPages
        if (currentPage > tp) currentPage = tp
        if (currentPage < 1) currentPage = 1
        context.drawCenteredTextWithShadow(textRenderer,
            Text.translatable("cobblemarket.gui.page", currentPage, tp).formatted(Formatting.GRAY),
            centerX, 32, 0xFFFFFF)

        val dividerY = 44
        drawPanelDivider(context, leftX + panelWidth / 2, dividerY)
        // 底部分割线：列表最后一行下方 4px（照精灵市场分页布局），按钮在其与背景底边之间居中
        val listBottom = getListStartY() + maxVisible() * rowHeight
        drawPanelDivider(context, leftX + panelWidth / 2, listBottom + 4)

        if (pokemon.isEmpty()) {
            context.drawCenteredTextWithShadow(textRenderer,
                Text.translatable(loadState.emptyKey("cobblemarket.return.pokemon_empty")).formatted(Formatting.GRAY),
                centerX, 100, 0xFFFFFF)
        }

        val startY = getListStartY()
        val visible = pageItems()

        val startOffset = 0
        visible.forEachIndexed { i, p ->
            val y = startY + i * rowHeight
            val iconX = leftX + 2
            val iconY = y + 2

            context.matrices.push()
            context.matrices.translate(iconX.toDouble(), iconY.toDouble(), 0.0)
            context.matrices.scale(iconSize / 66f, iconSize / 66f, 1f)
            context.drawTexture(SLOT_TEXTURE, 0, 0, 0f, 0f, 66, 66, 66, 66)
            context.matrices.pop()

            // iconData 按当前页重建，索引即行号
            renderPokemonIcon(context, startOffset + i, iconX, iconY, iconSize, delta = delta, preview = i == hoveredRow)

            val tc = typeColor(if (p.primaryType.isNotEmpty()) p.primaryType else "cobblemon.type.normal")
            // 图标链：球种 → 名字（属性色）→ 星 → 性别 → 持有物（照搬精灵市场行）
            var sx = leftX + 26
            if (p.ball.isNotEmpty()) {
                iconData[startOffset + i]?.ballStack?.let { ballStack ->
                    com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                        itemStack = ballStack, x = sx.toDouble(), y = y + 6.0, scale = 0.6, matrixStack = context.matrices)
                }
                sx += 14
            }
            // 名字截断 54px ≈ 6 个汉字（超出带「…」）：名字后图标链固定 55px，等级 169 仍有余量
            val name = com.shusheng.cobblemarket.util.TextUtil.truncateString(speciesDisplay(p), 54)
            context.drawTextWithShadow(textRenderer, name, sx, y + 7, tc)
            sx += textRenderer.getWidth(name)
            if (p.shiny) {
                context.drawText(textRenderer, "★", sx + 2, y + 7, GOLD_COLOR, false)
                sx += 2 + textRenderer.getWidth("★")
            }
            sx += EntryBadgeRenderer.NAME_TAIL_GAP
            if (p.gender == "MALE" || p.gender == "FEMALE") {
                val gi = if (p.gender == "MALE") GENDER_ICON_MALE else GENDER_ICON_FEMALE
                com.cobblemon.mod.common.api.gui.blitk(matrixStack = context.matrices, texture = gi, x = sx, y = y + 7, width = 6, height = 8)
                sx += 8
            }
            iconData[startOffset + i]?.heldStack?.let { heldStack ->
                com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                    itemStack = heldStack, x = sx.toDouble(), y = y + 6.0, scale = 0.6, matrixStack = context.matrices)
                sx += 12
            }
            // 体型徽章（排在携带物图标之后，留 3px 空隙）
            if (p.sizeCategory.isNotEmpty()) {
                sx += 3
                sx += EntryBadgeRenderer.drawSizeBadgeIcon(context, p.sizeCategory, sx, y + 7)
            }
            // 等级右移（名字区最坏到 149px，右侧空白充足）
            val levelText = Text.translatable("cobblemarket.gui.lv").string + p.level
            context.drawText(textRenderer, levelText, leftX + 169, y + 7, 0x000000, false)
        }

        if (hoveredRow in visible.indices) {
            renderTooltip(context, visible[hoveredRow], hoveredRow, mouseX, mouseY)
        }

        prevButton?.active = currentPage > 1
        nextButton?.active = currentPage < totalPages
        // 边界时直接隐藏（2026-10-25 用户要求；置灰逻辑不变）
        prevButton?.visible = currentPage > 1
        nextButton?.visible = currentPage < totalPages
        claimButton?.active = pokemon.isNotEmpty()

        // 悬停预览大图：画在本界面内容全部之后才在面板之上（本界面无弹窗）
        val previewRowL = width / 2 - panelWidth / 2
        IconRegistry.entryInRow(mouseX.toDouble(), mouseY.toDouble(), previewRowL, previewRowL + panelWidth)
            ?.let { PokemonHoverPreview.render(context, it.renderable, it.state, previewRowL, height) }
    }

    private fun renderPokemonIcon(
        context: DrawContext, index: Int, x: Int, y: Int, size: Int, delta: Float = 0f,
        /** 本行是否被悬停（跟左侧大图一起走 walk）。**必须由调用方按行索引算**：
         *  早先用 `IconRegistry.isMouseInRow` 只看纵向，鼠标跑到面板外侧、只要 y 平齐也会触发动画（2026-09-15） */
        preview: Boolean = false
    ) {
        val data = iconData[index] ?: return run {
            val tc = 0x88888888.toInt()
            context.fill(x, y, x + size, y + size, tc)
        }
        // 动态模式：drawProfilePokemon 内部自会推进 FloatingState（与队伍界面同款），这里只控制是否传 delta；静态保持 0
        val useFloat = com.shusheng.cobblemarket.client.ClientConfig.iconAnimMode ==
            com.shusheng.cobblemarket.client.IconAnimMode.FLOAT
        try {
            PokemonIconRenderer.draw(
                context = context,
                renderable = data.renderable,
                state = data.state,
                x = x, y = y, size = size,
                delta = delta,
                animate = useFloat,
                // 鼠标停在这一行时进预览态（跟左侧大图一起走 walk）
                preview = preview
            )
        } catch (_: Exception) {
        }
        // 「非法」角标：贴图标**右上角**（见 [EntryBadgeRenderer.drawIllegalBadge]）。
        // ⚠ 这里画的是**已经在流转中**的精灵（下架 / 求购 / 拍卖取消回来的）⇒ 拿到手之前
        //   就该看出它带没带标记；下标口径与 iconData 一致（调用方传 `startOffset + i`）
        if (pokemon.getOrNull(index)?.illegal == true) {
            EntryBadgeRenderer.drawIllegalBadge(context, x, y, size)
        }
        // altfusion 融合证章角标（**右下角**，2026-11-30）
        if (pokemon.getOrNull(index)?.let { EntryBadgeRenderer.hasAltFusionMark(it.marks) } == true) {
            EntryBadgeRenderer.drawAltFusionBadge(context, x, y, size)
        }
        // Fusionmon 融合徽章：左下角（与其它角标各占一角，不重叠）
        if (pokemon.getOrNull(index)?.let { EntryBadgeRenderer.isFusionmon(it.aspects) } == true) {
            EntryBadgeRenderer.drawFusionmonBadge(context, x, y, size)
        }
    }

    // tooltip 内容缓存：内容只取决于条目，悬停同一行时每帧重建全部文本行是悬停掉帧主因
    private var tooltipCacheKey: UUID? = null
    private var tooltipCacheLines: List<Pair<Text?, Int>> = emptyList()
    private var tooltipCacheHeldLine = -1
    private var tooltipCacheMaxWidth = 0
    /** 能力值六边形（2026-11-05）：与市场行悬停窗同款 */
    private var tooltipCacheChartScale = 0f
    private var tooltipCacheChartWidth = 0
    private var tooltipCacheChartLeftInset = 0
    private var tooltipCacheTextMaxW = 0
    private var tooltipCacheStats: IntArray? = null
    /** 证章图标行索引（-1 = 无证章） */
    private var tooltipCacheMovesLine = -1
    private var tooltipCacheMarksLine = -1

    private fun renderTooltip(context: DrawContext, p: PokemonPreview, index: Int, mx: Int, my: Int) {
        // 文本行缓存：悬停同一行时内容不变，只在悬停目标变化时重建（见 tooltipCacheKey 注释）
        if (tooltipCacheKey != p.uuid) {
            tooltipCacheKey = p.uuid
            val hp = StatNames.HP
            val atk = StatNames.ATK
            val def = StatNames.DEF
            val spa = StatNames.SP_ATK
            val spd = StatNames.SP_DEF
            val spe = StatNames.SPEED
            val typeText = Text.translatable(p.primaryType).string +
                if (p.secondaryType.isNotEmpty()) " + ${Text.translatable(p.secondaryType).string}" else ""

            val lines = mutableListOf<Pair<Text?, Int>>()
            lines.add(EntryBadgeRenderer.nameWithLevelLine(
                EntryBadgeRenderer.withFusionMarker(
                    EntryBadgeRenderer.nameWithShinyStar(speciesDisplay(p), p.shiny),
                    EntryBadgeRenderer.isFusionmon(p.aspects)
                ),
                p.primaryType, p.level) to 0xFFFFFF)
            // 昵称行：**名字下面一行**、有才画（用户 2026-10-06 定）——
            // ⚠ 必须插在**名字行之后**（索引 0 那行会额外画公母/体型图标）
            EntryBadgeRenderer.nicknameLine(p.nickname)?.let { lines.add(it to 0xFFFFFF) }
            lines.add(com.shusheng.cobblemarket.util.TypeTextColors.typeLineWithTera(
                p.primaryType, p.secondaryType, p.teraType) to 0xFFFFFF)
            // 极巨行：属性行下面、有才显示（与市场侧走同一个组装入口）
            com.shusheng.cobblemarket.util.PokemonExtraLines.dynamax(p.gmaxFactor, p.dmaxLevel)
                ?.let { lines.add(it to 0xFFFFFF) }
            // 性格 + 特性同一行：走共用入口（两段间的间距只在 EntryBadgeRenderer 里定义）
            lines.add(EntryBadgeRenderer.natureAbilityLine(p.natureBase, p.nature, p.ability) to 0xFFFFFF)
            // 球种行：性格特性下面（与 EntryBadgeRenderer 的行顺序一致）；球名走**稀有度色**
            p.ball.takeIf { it.isNotEmpty() }?.let {
                lines.add(com.shusheng.cobblemarket.util.ItemNameText.ballLine(it, p.ballItem) to 0xFFFFFF)
            }
            val hasHeldItem = p.heldItemId.isNotEmpty() &&
                Identifier.tryParse(p.heldItemId)?.let { Registries.ITEM.get(it) != Registries.ITEM.get(Identifier.of("minecraft", "air")) } == true
            var heldItemLine = -1
            if (hasHeldItem) {
                heldItemLine = lines.size
                lines.add(Text.translatable("cobblemarket.gui.tooltip_held") to 0xFFFFFF)
            }
            lines.add(Text.translatable("cobblemarket.gui.tooltip_ivs") to 0xFFFFFF)
            lines.add(Text.literal("  $hp: ${com.shusheng.cobblemarket.util.TextUtil.ivText(p.ivsHp, p.htHp)}").append(Text.literal("  EV: ${p.evsHp}").formatted(Formatting.RED)) to 0x66FF66); lines.add(Text.literal("  $atk: ${com.shusheng.cobblemarket.util.TextUtil.ivText(p.ivsAtk, p.htAtk)}").append(Text.literal("  EV: ${p.evsAtk}").formatted(Formatting.RED)) to 0xFF6666)
            lines.add(Text.literal("  $def: ${com.shusheng.cobblemarket.util.TextUtil.ivText(p.ivsDef, p.htDef)}").append(Text.literal("  EV: ${p.evsDef}").formatted(Formatting.RED)) to 0xFFCC66); lines.add(Text.literal("  $spa: ${com.shusheng.cobblemarket.util.TextUtil.ivText(p.ivsSpAtk, p.htSpAtk)}").append(Text.literal("  EV: ${p.evsSpAtk}").formatted(Formatting.RED)) to 0x6699FF)
            lines.add(Text.literal("  $spd: ${com.shusheng.cobblemarket.util.TextUtil.ivText(p.ivsSpDef, p.htSpDef)}").append(Text.literal("  EV: ${p.evsSpDef}").formatted(Formatting.RED)) to 0x66FF99); lines.add(Text.literal("  $spe: ${com.shusheng.cobblemarket.util.TextUtil.ivText(p.ivsSpd, p.htSpd)}").append(Text.literal("  EV: ${p.evsSpd}").formatted(Formatting.RED)) to 0xFF99FF); lines.add(Text.translatable("cobblemarket.gui.friendship", p.friendship) to 0xFF99CC)
            // 初始训练家行：亲密度下面（与市场侧同位置；没有则整行不占位）
            com.shusheng.cobblemarket.util.PokemonExtraLines.originalTrainer(p.originalTrainer)
                ?.let { lines.add(it to 0xFFFFFF) }

            // 技能块（**总是画** —— Cobblemon 里不存在没技能的精灵）：分割线 + 两行技能 + 分割线
            var movesLine = -1
            if (MoveText.hasAny(p.moves)) {
                movesLine = lines.size
                lines.add(null to 0)
            }
            // 证章区块：技能块下方，图标行 + 下分割线（与技能块共用上分割线；照市场悬停 tooltip）
            var marksLine = -1
            if (p.marks.isNotEmpty()) {
                marksLine = lines.size
                lines.add(null to 0)
                lines.add(null to 0)
            }
            var mw = 0; lines.forEach { it.first?.let { t -> mw = maxOf(mw, textRenderer.getWidth(t)) } }
            // 名字行尾部图标（公母 + 体型徽章）不计入文本宽度，单独补上
            lines[0].first?.let { mw = maxOf(mw, EntryBadgeRenderer.nameLineWidth(it, p.gender, p.sizeCategory)) }
            if (heldItemLine >= 0) {
                mw = maxOf(mw, textRenderer.getWidth(lines[heldItemLine].first) + 14)
            }
            mw = maxOf(mw, EntryBadgeRenderer.movesBlockWidth(p.moves))
            // 能力值六边形（2026-11-05）：与市场行悬停窗同款 —— 顶部对齐、按可用高度反算
            val textMaxW = mw
            val chartStats = com.shusheng.cobblemarket.client.StatsChart.of(p)
            var chartScale = 0f
            var chartW = 0
            var chartInset = 0
            if (chartStats != null) {
                val blockTopLine = when {
                    movesLine >= 0 -> movesLine
                    marksLine >= 0 -> marksLine
                    else -> lines.size
                }
                chartScale = com.shusheng.cobblemarket.client.StatsChart.scaleForAvailableHeight(blockTopLine * 10 - 1)
                chartW = com.shusheng.cobblemarket.client.StatsChart.widthFor(chartScale)
                chartInset = com.shusheng.cobblemarket.client.StatsChart.leftInset(textRenderer, chartScale)
                mw = maxOf(mw, textMaxW + 4 + chartW - chartInset)
            }
            // ⚠ 证章**不再参与** mw（方向反过来：**窗口宽度决定证章排几个**，见 [EntryBadgeRenderer.marksPerRow]）
            tooltipCacheLines = lines
            tooltipCacheHeldLine = heldItemLine
            tooltipCacheMaxWidth = mw
            tooltipCacheMovesLine = movesLine
            tooltipCacheMarksLine = marksLine
            tooltipCacheChartScale = chartScale
            tooltipCacheChartWidth = chartW
            tooltipCacheChartLeftInset = chartInset
            tooltipCacheTextMaxW = textMaxW
            tooltipCacheStats = chartStats
        }
        val lines = tooltipCacheLines
        val heldItemLine = tooltipCacheHeldLine
        val movesLine = tooltipCacheMovesLine
        val marksLine = tooltipCacheMarksLine
        val mw = tooltipCacheMaxWidth
        val chartScale = tooltipCacheChartScale
        val chartW = tooltipCacheChartWidth
        val chartInset = tooltipCacheChartLeftInset
        val textMaxW = tooltipCacheTextMaxW
        val chartStats = tooltipCacheStats

        val pad = 4
        val tx = minOf(mx + 12, width - mw - 12)
        // 证章超过一行时第二行「+N」额外占 12px（一行放几个**跟随可用宽 mw**，见 [EntryBadgeRenderer.marksPerRow]）
        val marksExtra = if (marksLine >= 0 && p.marks.size > EntryBadgeRenderer.marksPerRow(mw)) 12 else 0
        val th = lines.size * 10 + pad + marksExtra + EntryBadgeRenderer.movesBlockExtra(p.moves)
        val ty = if (my - th - 4 <= 0) minOf(my + 12, height - th) else my - th - 4

        context.matrices.push(); context.matrices.translate(0.0, 0.0, 400.0)
        drawNineSlice(context, ROW_BACKGROUND_TEXTURE, tx - pad, ty - pad, mw + 2 * pad, th + pad, 1, ROW_BACKGROUND_TEX_H)
        // 能力值六边形：与市场同款，从内容顶部画
        if (chartStats != null) {
            val centerX = (tx + textMaxW + 4 - chartInset + chartW / 2f).toInt()
            com.shusheng.cobblemarket.client.StatsChart.draw(
                context, textRenderer, centerX, ty, chartStats, chartScale,
            )
        }
        var rowY = ty
        lines.forEachIndexed { i, (line, color) ->
            if (line == null && i == movesLine) {
                // 技能块：分割线 + 两行技能 + 分割线（左对齐版，分割线撑满提示框全宽）
                rowY += EntryBadgeRenderer.drawMovesBlockLeft(context, p.moves, tx, mw, rowY)
            } else if (line == null && i == marksLine) {
                // 证章图标行：**居中**排（2026-09-29 统一口径，见 docs/pokemon_info_surfaces.md 第七节；「+N」同样居中）
                rowY += EntryBadgeRenderer.drawMarksRow(context, p.marks, tx, rowY, mw, centered = true)
            } else if (line == null) {
                // 分割线：1px 灰线，撑满提示框全宽（与信息区分隔线一致，不随证章数量变化）
                val rowW = mw
                context.fill(tx, rowY + 4, tx + rowW, rowY + 5, 0xFF888888.toInt())
                rowY += 10
            } else if (i == heldItemLine) {
                context.drawTextWithShadow(textRenderer, line, tx, rowY, color)
                val heldIconX = tx + textRenderer.getWidth(line) + 2
                iconData[index]?.heldStack?.let { heldStack ->
                    com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
                        itemStack = heldStack,
                        x = heldIconX.toDouble(),
                        y = rowY + 0.0,
                        scale = 0.6,
                        matrixStack = context.matrices
                    )
                }
                // 玩家把携带物设成「隐藏」时注明一句（模型上不显示它，而信息行照常列出）—— 用户 2026-09-26
                if (!p.heldItemVisible) {
                    context.drawTextWithShadow(
                        textRenderer, Text.translatable("cobblemarket.gui.held_hidden"), heldIconX + 12, rowY, 0xAAAAAA
                    )
                }
                rowY += 10
            } else if (i == 0) {
                // 第一行（名字★Lv）带公母图标
                EntryBadgeRenderer.drawNameLineLeft(context, line, p.gender, tx, rowY, color, p.sizeCategory)
                rowY += 10
            } else {
                context.drawTextWithShadow(textRenderer, line, tx, rowY, color)
                rowY += 10
            }
        }
        context.matrices.pop()
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        // 图标点击叫声：弹窗图标精确命中（本界面无弹窗），行内整行可点（行尾无按钮）
        if (button == 0 && !IconCryClick.playIconAt(mouseX, mouseY)) {
            val rowL = width / 2 - panelWidth / 2
            IconCryClick.playRowAt(mouseX, mouseY, rowL, rowL + panelWidth)
        }
        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun shouldPause() = false

    private companion object {
        val SLOT_TEXTURE = Identifier.of("cobblemarket", "textures/gui/pokemon/pokemon_slot.png")
        val GENDER_ICON_MALE = Identifier.of("cobblemon", "textures/gui/pc/gender_icon_male.png")
        val GENDER_ICON_FEMALE = Identifier.of("cobblemon", "textures/gui/pc/gender_icon_female.png")
        /** 补发请求最小间隔：服务端 request_pokemon_return 节流 500ms + 100ms 余量，防网络抖动边界丢弃 */
        const val PAGE_CLICK_INTERVAL_MS = 600L
    }
}
