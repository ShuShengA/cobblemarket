package com.shusheng.cobblemarket.finance

import com.shusheng.cobblemarket.permission.MarketPermissions
import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.config.CobbleMarketConfig
import com.shusheng.cobblemarket.platform.getPlayerIp
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtList
import net.minecraft.registry.RegistryWrapper
import net.minecraft.server.MinecraftServer
import net.minecraft.world.PersistentState
import java.util.UUID

/** 贷款来源：柜台（现金贷/借呗）、购精灵、购物品（后两者为消费贷/喵喵支付；拍卖出价入口已拍板砍掉） */
enum class LoanSource { COUNTER, POKEMON_BUY, ITEM_BUY }

/** 贷款状态机：ACTIVE 正常 → OVERDUE 逾期 → BAD_DEBT 坏账；CLOSED 已结清 */
enum class LoanStatus { ACTIVE, OVERDUE, BAD_DEBT, CLOSED }

/** 单笔贷款（现金贷/消费贷统一模型：等额本金 + 按天利息实算） */
data class LoanRecord(
    val id: Long,
    val playerUuid: UUID,
    val playerName: String,
    /** 本金总额（金额一律 Long，与市场挂单/冻结金一致） */
    val principal: Long,
    /** 期数（每期 PERIOD_DAYS 天 = 7 天） */
    val periodsTotal: Int,
    /** 已还期数 */
    val periodsPaid: Int,
    /** 借款时刻（历史界面显示用；lastRepayAt 会被每次还款刷新，不能复用） */
    val createdAt: Long,
    /** 上次还款时刻：利息实算基准 */
    val lastRepayAt: Long,
    /** 日利率快照（创建时从配置取，改配置不影响存量贷款） */
    val dailyRate: Double,
    val source: LoanSource,
    val status: LoanStatus,
    /** 已发「到期前 1 天提醒」的期号（每期提醒一次，防扫描重复刷屏；批次 7） */
    val dueRemindedPeriods: Int = 0
) {
    /** 剩余本金（提前结清也用它；CLOSED 后恒 0，防报表/界面显示残留尾差） */
    val remainingPrincipal: Long get() =
        if (status == LoanStatus.CLOSED) 0
        else principal - periodPrincipal * periodsPaid

    /** 基准每期本金（Long 整除向下取整） */
    val periodPrincipal: Long get() = principal / periodsTotal

    /** 下期应还本金：最后一期兜底整除尾差（1000 分 3 期 → 333/333/334），玩家本金足额实还、池子不亏 */
    val nextPeriodPrincipal: Long get() =
        if (periodsPaid >= periodsTotal - 1) principal - periodPrincipal * (periodsTotal - 1)
        else periodPrincipal

    /** 距上次还款的利息（实算）：剩余本金 × 日利率 × 天数，四舍五入 */
    fun interestSince(now: Long): Long {
        if (status == LoanStatus.CLOSED) return 0
        val days = ((now - lastRepayAt).coerceAtLeast(0)).toDouble() / DAY_MS
        return Math.round(remainingPrincipal * dailyRate * days)
    }

    /**
     * 到期期数（固定基准：一期 PERIOD_DAYS 天 ⇒ 借后第 7/14/21 天…，与还款解耦，
     * 防滚动基准「还一期欠二期却算追平」的欠期蒸发）。利息基准仍是 lastRepayAt（每次还款刷新），两职责分离。
     */
    fun duePeriodsAt(now: Long): Int =
        minOf(periodsTotal, (((now - createdAt).coerceAtLeast(0)) / PERIOD_MS_LONG).toInt())

    /**
     * 逾期天数：距最早欠期（第 periodsPaid+1 期）到期日已过的**整天数**（真实天，不是期数）；
     * 未欠期返回 0（批次 6 制裁档位 7/14/30 天按真实天判，与期界无关）。
     */
    fun overdueDaysAt(now: Long): Long {
        if (duePeriodsAt(now) <= periodsPaid) return 0
        val firstDueAt = createdAt + (periodsPaid + 1) * PERIOD_MS_LONG
        return ((now - firstDueAt).coerceAtLeast(0)) / DAY_MS_LONG
    }

    companion object {
        const val DAY_MS = 24.0 * 60 * 60 * 1000
        const val DAY_MS_LONG = 24L * 60 * 60 * 1000

        /**
         * 一期几天 —— 配置（finance.loanPlans 注释）与界面文案（loan.confirm_each「每 7 天一期」）都按 7 天写，
         * 改这里要同步它们（喵喵支付日利率 = 每期费率 ÷ PERIOD_DAYS，也由它决定）。
         * ⚠ 期界换算一律用它（[PERIOD_MS_LONG]）；按**天**算利息的地方（[interestSince] 的 DAY_MS）不受影响
         */
        const val PERIOD_DAYS = 7L

        /** 期界时长（一期 = PERIOD_DAYS 天）：到期期数 / 逾期起算日 / 到期提醒的基准换算是它，不是 DAY_MS_LONG */
        const val PERIOD_MS_LONG = PERIOD_DAYS * DAY_MS_LONG
    }
}

/** 防刷 IP 记录（30 天窗口） */
data class IpEntry(val ip: String, val at: Long)

/** 活期存款账户（本金 + 结算基准；利息按天实算，查看/取款时结算入本金并刷新基准） */
data class DepositAccount(
    val principal: Long,
    val lastSettleAt: Long
)

/**
 * 成交记录（额度公式数据源，买入方视角）：countedAmount 为防刷三层在成交时快照判定后的实际计入额
 * （贷款/交易对/IP 状态随时间变，事后回算会失真；0 = 全额不计）。
 */
data class TradeRecord(
    /** 原始成交价（全服累计成交额用） */
    val amount: Long,
    val at: Long,
    val counterpartyUuid: UUID,
    /** 计入交易额的金额（防刷三层后；同 IP 降权为 amount×0.9） */
    val countedAmount: Long
)

/**
 * 一笔「禁止借款」（金融管理界面维护）。
 *
 * ⚠ [blockedBy] / [reason] 里可能是 `$` 开头的**词条键**（系统来源），显示前一律过
 *   `BanState.reasonText(...)` —— 与封禁账本同一套约定，账本与界面都**语言中立**。
 */
data class LoanBlockEntry(
    val playerUuid: UUID,
    val playerName: String,
    /** 执行者（管理员名，或系统来源的 `$词条键`） */
    val blockedBy: String,
    val blockedAt: Long,
    /** null = 永久 */
    val expiresAt: Long?,
    val reason: String
) {
    fun expired(now: Long): Boolean = expiresAt != null && expiresAt <= now
}

/**
 * **一条卡片申请禁令**（2026-10-28）：某玩家在这段时间内不能申请某一种卡。
 *
 * key = `uuid|cardKind` ⇒ 同一个玩家**两张卡各可一行**（用户 2026-10-28 明确要求）。
 * 与「禁止借款」（[LoanBlockEntry]）是**两套独立名单**：那个按玩家一条、拦借款；
 * 这个按（玩家, 卡种）拦卡片**申请**。
 */
data class CardApplyBlockEntry(
    val playerUuid: UUID,
    /** `purple` / `black` */
    val cardKind: String,
    val playerName: String,
    /** 执行者（管理员名；收回卡自动加时也是管理员名） */
    val blockedBy: String,
    val blockedAt: Long,
    /** null = 永久 */
    val expiresAt: Long?,
    val reason: String
) {
    fun expired(now: Long): Boolean = expiresAt != null && expiresAt <= now
}

/**
 * 金融系统持久化状态（world/data/cobblemarket_finance.dat，PersistHelper/StateBackup 自动兜底）：
 * 准备金池是所有借贷资金的唯一进出口（可为负 = 服主负债）；贷款表保存每笔借贷的状态机；
 * 全服累计成交额仅入口展示用；IP 记录供额度防刷。
 */
class FinanceState private constructor() : PersistentState() {

    private var reservePool: Long = 0L
    private val loans = mutableMapOf<Long, LoanRecord>()
    private var nextLoanId: Long = 1L
    private var totalTradingVolume: Long = 0L
    private val ipHistory = mutableMapOf<UUID, MutableList<IpEntry>>()
    private val tradeRecords = mutableMapOf<UUID, MutableList<TradeRecord>>()
    /** 每玩家历史累计计入额（窗口清理后仍保留，供额度公式历史项） */
    private val totalCountedVolume = mutableMapOf<UUID, Long>()
    /** 活期存款：本金（利息不预存，查看/取款时实算结算入账）+ 上次结算时刻（存取刷新） */
    private val deposits = mutableMapOf<UUID, DepositAccount>()
    /** 喵喵紫卡持有者（额度凭证绑状态不绑物品；上限由配置 purpleCardCount 控制） */
    private val purpleCardHolders = mutableSetOf<UUID>()
    /** 紫卡加入时间（持有者排行展示：先申请在前；旧存档无该字段默认 0 排最前） */
    private val purpleCardAddedAt = mutableMapOf<UUID, Long>()
    /** 喵喵黑卡持有者（比紫卡高一级；额度/手续费减免黑卡覆盖紫卡；上限由配置 blackCardCount 控制） */
    private val blackCardHolders = mutableSetOf<UUID>()
    /** 黑卡加入时间（同上） */
    private val blackCardAddedAt = mutableMapOf<UUID, Long>()
    /**
     * 「禁止借款」名单（金融管理节点维护）。
     *
     * ⚠ 与封禁系统**无关** —— 用户 2026-10-05 定：「金融的事归金融侧」：
     *   原先它是封禁弹窗里的一枚开关（`BanInfo.blockLoan`），现改成金融管理界面自己的名单。
     * ⚠ 逾期本身另有独立判据拦借款（`FinanceNetwork` 借款 handler），与本名单**并列、互不替代**。
     */
    private val loanBlocks = mutableMapOf<UUID, LoanBlockEntry>()
    /** 卡片申请禁令：key = `uuid|cardKind`（同一玩家两张卡可各一条，2026-10-28） */
    private val cardApplyBlocks = mutableMapOf<String, CardApplyBlockEntry>()
    /**
     * 人工额度修正量（正 = 加、负 = 减；**清零 = 填一个足够大的负数**）。
     *
     * ⚠ 与额度公式**并存**：公式算的是 base，这里是**叠加在它之上的修正** ——
     *   直接改写公式结果的话，下次重算就被冲掉了（本项目「两处各自算同一个量」的老坑）。
     * ⚠ 只对**非持卡**玩家有意义：持卡玩家的额度 = 配置固定值，不走公式（见 `creditLimitFor`）。
     */
    private val creditAdjust = mutableMapOf<UUID, Long>()

    // ── 准备金池 ──

    fun getReservePool(): Long = reservePool

    /** 准备金入账（还款本金/利息 100% 进池） */
    fun depositReserve(amount: Long) {
        if (amount <= 0) return
        reservePool += amount
        markDirty()
    }

    /** 准备金出账（借款/信用支付垫付从池子出）；允许为负 = 服主负债（OP 面板红色告警） */
    fun withdrawReserve(amount: Long): Boolean {
        if (amount <= 0) return false
        reservePool -= amount
        markDirty()
        return true
    }

    // ── 贷款状态机 ──

    fun getLoan(id: Long): LoanRecord? = loans[id]

    fun getLoansByPlayer(playerUuid: UUID): List<LoanRecord> =
        loans.values.filter { it.playerUuid == playerUuid }

    fun getAllLoans(): List<LoanRecord> = loans.values.toList()

    /** 创建贷款：分配自增 ID，状态 ACTIVE，初始 lastRepayAt = 当前时刻 */
    fun createLoan(
        playerUuid: UUID,
        playerName: String,
        principal: Long,
        periodsTotal: Int,
        dailyRate: Double,
        source: LoanSource,
        now: Long
    ): LoanRecord {
        val record = LoanRecord(
            id = nextLoanId++,
            playerUuid = playerUuid,
            playerName = playerName,
            principal = principal,
            periodsTotal = periodsTotal,
            periodsPaid = 0,
            createdAt = now,
            lastRepayAt = now,
            dailyRate = dailyRate,
            source = source,
            status = LoanStatus.ACTIVE
        )
        loans[record.id] = record
        markDirty()
        return record
    }

    /** 还款一期：期数 +1，刷新计息基准；满期转 CLOSED，追平欠期回 ACTIVE（解除逾期），仍欠期保持 OVERDUE */
    fun recordRepayment(id: Long, now: Long): Boolean {
        val record = loans[id] ?: return false
        if (record.status == LoanStatus.CLOSED || record.status == LoanStatus.BAD_DEBT) return false
        val paid = record.periodsPaid + 1
        val status = when {
            paid >= record.periodsTotal -> LoanStatus.CLOSED
            paid >= record.duePeriodsAt(now) -> LoanStatus.ACTIVE
            else -> LoanStatus.OVERDUE
        }
        loans[id] = record.copy(periodsPaid = paid, lastRepayAt = now, status = status)
        markDirty()
        return true
    }

    /** 提前结清：剩余期数一次付清，直接 CLOSED（本金=剩余本金，利息=调用方实算后扣收） */
    fun settleLoan(id: Long, now: Long): Boolean {
        val record = loans[id] ?: return false
        if (record.status == LoanStatus.CLOSED || record.status == LoanStatus.BAD_DEBT) return false
        loans[id] = record.copy(periodsPaid = record.periodsTotal, lastRepayAt = now, status = LoanStatus.CLOSED)
        markDirty()
        return true
    }

    /** 逾期标记（到期划扣不足时进入） */
    fun markOverdue(id: Long): Boolean {
        val record = loans[id] ?: return false
        if (record.status != LoanStatus.ACTIVE) return false
        loans[id] = record.copy(status = LoanStatus.OVERDUE)
        markDirty()
        return true
    }

    /** 坏账（逾期 30 天冲销后标记；只标记不改池，冲销决策在调用方） */
    fun markBadDebt(id: Long): Boolean {
        val record = loans[id] ?: return false
        if (record.status == LoanStatus.CLOSED) return false
        loans[id] = record.copy(status = LoanStatus.BAD_DEBT)
        markDirty()
        return true
    }

    /** 标记第 n 期已发「到期前 1 天提醒」（每期一次，防扫描重复；批次 7） */
    fun markDueReminded(id: Long, period: Int): Boolean {
        val record = loans[id] ?: return false
        if (record.dueRemindedPeriods >= period) return false
        loans[id] = record.copy(dueRemindedPeriods = period)
        markDirty()
        return true
    }

    /**
     * 撤销玩家全部坏账（服主干预，批次 7）：删除 BAD_DEBT 贷款记录（审计 CSV 已有 BAD_DEBT 事件留痕），
     * 返回撤销的贷款列表（调用方逐笔写撤销审计）。删除后借款校验恢复放行；冻结由调用方 syncFreeze 重新评估。
     */
    fun clearBadDebts(playerUuid: UUID): List<LoanRecord> {
        val removed = loans.values.filter { it.playerUuid == playerUuid && it.status == LoanStatus.BAD_DEBT }.toList()
        removed.forEach { loans.remove(it.id) }
        if (removed.isNotEmpty()) markDirty()
        return removed
    }

    /** 坏账总额（未收回本金合计；OP 面板展示，批次 7） */
    fun getBadDebtTotal(): Long =
        loans.values.filter { it.status == LoanStatus.BAD_DEBT }.sumOf { it.remainingPrincipal.toLong() }

    /**
     * 清理已结清贷款（批次 7）：CLOSED 且结清（lastRepayAt）超过保留期的记录从状态删除，
     * 防存档无限膨胀（审计 CSV 是长期账本，历史照常可查）；逾期/坏账永久保留（制裁/禁借依据）。
     * 返回清理笔数。
     */
    fun purgeClosedLoans(now: Long, retainDays: Long): Int {
        val expired = loans.values.filter {
            it.status == LoanStatus.CLOSED && now - it.lastRepayAt > retainDays * LoanRecord.DAY_MS_LONG
        }
        expired.forEach { loans.remove(it.id) }
        if (expired.isNotEmpty()) markDirty()
        return expired.size
    }

    // ── 喵喵紫卡（额度凭证：持有者额度 = 配置固定值 − 欠款；物品只是凭证，状态才是额度依据） ──

    fun isPurpleCardHolder(uuid: UUID): Boolean = uuid in purpleCardHolders

    /**
     * 加紫卡。**审计账本收口在这里**（发放/收回共 4 个函数）—— 玩家自己申请 / 管理员命令
     * 这些入口全部自动覆盖，不会漏记。
     * @param operator 谁发的（玩家自己申请 = 他的名字；管理员命令 = 他的名 / 控制台 = "Server"）
     * @param targetName 持卡人名字（`FinanceState` 只有 UUID，名字由调用方给）
     */
    fun addPurpleCardHolder(uuid: UUID, operator: String, targetName: String): Boolean {
        if (!purpleCardHolders.add(uuid)) return false
        purpleCardAddedAt[uuid] = System.currentTimeMillis()
        markDirty()
        FinanceChangeLogger.log(operator, targetName, uuid, FinanceChangeLogger.ACTION_CARD_GRANT, cardKind = "purple")
        return true
    }

    fun removePurpleCardHolder(uuid: UUID, operator: String, targetName: String): Boolean {
        if (!purpleCardHolders.remove(uuid)) return false
        purpleCardAddedAt.remove(uuid)
        markDirty()
        FinanceChangeLogger.log(operator, targetName, uuid, FinanceChangeLogger.ACTION_CARD_REVOKE, cardKind = "purple")
        return true
    }

    fun getPurpleCardHolderCount(): Int = purpleCardHolders.size

    fun getAllPurpleCardHolders(): Set<UUID> = purpleCardHolders.toSet()

    /** 紫卡加入时间（排行用；旧存档无记录默认 0 = 排最前） */
    fun getPurpleCardAddedAt(uuid: UUID): Long = purpleCardAddedAt[uuid] ?: 0L

    // ── 喵喵黑卡（高级卡：申请硬条件=持有紫卡） ──

    fun isBlackCardHolder(uuid: UUID): Boolean = uuid in blackCardHolders

    /** 加黑卡；[operator] / [targetName] 同 [addPurpleCardHolder]（账本收口在同一套里） */
    fun addBlackCardHolder(uuid: UUID, operator: String, targetName: String): Boolean {
        if (!blackCardHolders.add(uuid)) return false
        blackCardAddedAt[uuid] = System.currentTimeMillis()
        markDirty()
        FinanceChangeLogger.log(operator, targetName, uuid, FinanceChangeLogger.ACTION_CARD_GRANT, cardKind = "black")
        return true
    }

    fun removeBlackCardHolder(uuid: UUID, operator: String, targetName: String): Boolean {
        if (!blackCardHolders.remove(uuid)) return false
        blackCardAddedAt.remove(uuid)
        markDirty()
        FinanceChangeLogger.log(operator, targetName, uuid, FinanceChangeLogger.ACTION_CARD_REVOKE, cardKind = "black")
        return true
    }

    /** 黑卡加入时间（排行用；旧存档无记录默认 0 = 排最前） */
    fun getBlackCardAddedAt(uuid: UUID): Long = blackCardAddedAt[uuid] ?: 0L

    fun getBlackCardHolderCount(): Int = blackCardHolders.size

    fun getAllBlackCardHolders(): Set<UUID> = blackCardHolders.toSet()

    /** 玩家历史累计计入成交额（申请条件「消费金额」口径） */
    fun getTotalCountedVolumeOf(playerUuid: UUID): Long = totalCountedVolume[playerUuid] ?: 0L

    // ── 禁止借款名单（金融管理界面维护；与封禁系统无关） ──

    /** 取某人当前生效的禁借条目；已到期的一并清掉（惰性清理，照 `BanState.getBanInfo`） */
    fun getLoanBlock(uuid: UUID, now: Long): LoanBlockEntry? {
        val e = loanBlocks[uuid] ?: return null
        if (e.expired(now)) {
            loanBlocks.remove(uuid)
            markDirty()
            return null
        }
        return e
    }

    /** 是否被禁止借款（借款闸的判据） */
    fun isLoanBlocked(uuid: UUID, now: Long): Boolean = getLoanBlock(uuid, now) != null

    /** 全部生效中的禁借条目（界面列表用；新的在前，与封禁列表一致） */
    fun getActiveLoanBlocks(now: Long): List<LoanBlockEntry> {
        val expired = loanBlocks.values.filter { it.expired(now) }
        if (expired.isNotEmpty()) {
            expired.forEach { loanBlocks.remove(it.playerUuid) }
            markDirty()
        }
        return loanBlocks.values.sortedByDescending { it.blockedAt }
    }

    /** 加一笔禁借（**覆盖式**：同一玩家再禁一次 = 改时长/理由，起点重新计时 —— 照 `BanState.ban`） */
    fun blockLoan(uuid: UUID, name: String, operator: String, expiresAt: Long?, reason: String): LoanBlockEntry {
        val e = LoanBlockEntry(uuid, name, operator, System.currentTimeMillis(), expiresAt, reason)
        loanBlocks[uuid] = e
        markDirty()
        return e
    }

    /** 改一笔禁借（**保留原起点、只改终点** —— 与封禁的「编辑」同一口径） */
    fun editLoanBlock(uuid: UUID, operator: String, expiresAt: Long?, reason: String): LoanBlockEntry? {
        val old = loanBlocks[uuid] ?: return null
        val e = old.copy(blockedBy = operator, expiresAt = expiresAt, reason = reason)
        loanBlocks[uuid] = e
        markDirty()
        return e
    }

    /** 解禁借；返回被解掉的那笔（没有则 null），照 `BanState.unban` */
    fun unblockLoan(uuid: UUID): LoanBlockEntry? {
        val removed = loanBlocks.remove(uuid) ?: return null
        markDirty()
        return removed
    }

    // ── 卡片申请禁令（2026-10-28）──

    private fun cardBlockKey(uuid: UUID, kind: String) = "$uuid|$kind"

    /** 取某人某卡种当前生效的禁申条目；过期的顺手清掉（照 [getLoanBlock]） */
    fun getCardApplyBlock(uuid: UUID, kind: String, now: Long): CardApplyBlockEntry? {
        val key = cardBlockKey(uuid, kind)
        val e = cardApplyBlocks[key] ?: return null
        if (e.expired(now)) {
            cardApplyBlocks.remove(key)
            markDirty()
            return null
        }
        return e
    }

    /** 某人是否被禁止申请某卡种（申请闸的判据） */
    fun isCardApplyBlocked(uuid: UUID, kind: String, now: Long): Boolean =
        getCardApplyBlock(uuid, kind, now) != null

    /** 全部生效中的禁申条目（界面列表用；新的在前，与禁借列表一致） */
    fun getActiveCardApplyBlocks(now: Long): List<CardApplyBlockEntry> {
        val expired = cardApplyBlocks.values.filter { it.expired(now) }
        if (expired.isNotEmpty()) {
            expired.forEach { cardApplyBlocks.remove(cardBlockKey(it.playerUuid, it.cardKind)) }
            markDirty()
        }
        return cardApplyBlocks.values.sortedByDescending { it.blockedAt }
    }

    /**
     * 加一笔禁申（**覆盖式**：同一玩家同一卡种再禁一次 = 改时长/理由、起点重新计时 ——
     * 与 [blockLoan] / `BanState.ban` 同一口径）。
     */
    fun blockCardApply(
        uuid: UUID, kind: String, name: String, operator: String, expiresAt: Long?, reason: String
    ): CardApplyBlockEntry {
        val e = CardApplyBlockEntry(uuid, kind, name, operator, System.currentTimeMillis(), expiresAt, reason)
        cardApplyBlocks[cardBlockKey(uuid, kind)] = e
        markDirty()
        return e
    }

    /** 解禁申；返回被解掉的那笔（没有则 null） */
    fun unblockCardApply(uuid: UUID, kind: String): CardApplyBlockEntry? {
        val removed = cardApplyBlocks.remove(cardBlockKey(uuid, kind)) ?: return null
        markDirty()
        return removed
    }

    // ── 人工额度修正 ──

    /** 人工修正量（无 = 0） */
    fun getCreditAdjust(uuid: UUID): Long = creditAdjust[uuid] ?: 0L

    /** 设置人工修正量（0 = 清掉这条修正、回到纯公式） */
    fun setCreditAdjust(uuid: UUID, delta: Long) {
        if (delta == 0L) creditAdjust.remove(uuid) else creditAdjust[uuid] = delta
        markDirty()
    }

    /** 全部被人工调整过额度的玩家（额度管理页签的列表数据源） */
    fun getAdjustedPlayers(): Map<UUID, Long> = creditAdjust.toMap()

    /**
     * 全服额度排行（金融管理界面的「额度排行」页签）—— 按**当前可用额度**降序的前 [limit] 名。
     *
     * ⚠⭐ **性能**：`creditLimitFor` 每次都调 `debtOf`，而它是扫全表贷款 ⇒ 逐人调用就是 O(N×M)。
     *   这里**先把欠款按玩家归一次表**（O(M)），再逐个算（O(N)）⇒ O(N+M)。
     *   别图省事在循环里调 `creditLimitFor`（几千人 × 几千笔贷款 = 主线程上百万次操作）。
     * ⚠ 只列**有过成交记录**的玩家（`totalCountedVolume` 的键）—— 没交易过的人额度都是同一档下限，
     *   列进排行纯属噪声（要查他们用额度管理页签那个搜索框）。
     * ⚠ 欠款口径与 [debtOf] **逐字一致**（CLOSED / BAD_DEBT 除外、按玩家求和），别只改一处。
     */
    fun creditLimitRank(now: Long, limit: Int): List<Pair<UUID, Long>> {
        val debtByPlayer = debtIndex()
        return totalCountedVolume.keys
            .map { uuid -> uuid to creditLimitWithDebt(uuid, now, debtByPlayer[uuid] ?: 0L) }
            .sortedByDescending { it.second }
            .take(limit)
    }

    /**
     * 欠款索引：**一次**遍历贷款表建 `uuid → 未还本金`（已结清 / 坏账不计）。
     *
     * ⚠ 需要给**一批人**算额度时必须走它 —— 逐人调 [debtOf] 是每次全表扫描，全服就是 O(N×M)。
     */
    private fun debtIndex(): Map<UUID, Long> {
        val m = mutableMapOf<UUID, Long>()
        loans.values.forEach { l ->
            if (l.status == LoanStatus.CLOSED || l.status == LoanStatus.BAD_DEBT) return@forEach
            m.merge(l.playerUuid, l.remainingPrincipal.toLong(), Long::plus)
        }
        return m
    }

    /**
     * 批量取「未还本金 + 可用额度」（供全服玩家总览用）。
     *
     * @return uuid → (`未还本金`, `可用额度`)；名单里的人没贷款记录时返回 `(0, 公式值)`。
     * ⚠ 与 [creditLimitFor] **同口径**（含人工修正、已扣欠款、钳上下限），只是一次归表后批量算。
     */
    fun creditOverviewFor(uuids: Collection<UUID>, now: Long): Map<UUID, Pair<Long, Long>> {
        val debtByPlayer = debtIndex()
        return uuids.associateWith { uuid ->
            val debt = debtByPlayer[uuid] ?: 0L
            debt to creditLimitWithDebt(uuid, now, debt)
        }
    }

    /**
     * 自行申请紫卡资格校验（各门槛全部满足；0 = 不要求）：
     * 资产 = 当前现金余额（调用方传）、消费 = 历史买入成交额累计、额度 = 信用基础（无欠款公式值）、
     * 存款 = 净存款（活期存款 − 未还欠款，防借钱包装资产）、图鉴 = 遇见数/捕捉数（调用方传，遇见含捕捉）。
     */
    fun isPurpleCardEligible(playerUuid: UUID, cashBalance: Long, seenCount: Int, dexCount: Int, now: Long): Boolean {
        if (purpleCardHolders.contains(playerUuid)) return false
        // 升级替代互斥：已持有黑卡的玩家不能再申请紫卡（先收回黑卡）
        if (blackCardHolders.contains(playerUuid)) return false
        // 坏账硬拦截：30 天注销 = 永久失去借贷资格，额度凭证不再发放。
        // 不受 applyNoOverdue 开关影响（逾期是暂时的可恢复，坏账只有 OP 撤销才解除）；
        // 否则坏账玩家占着限量名额却一分借不出来（借款/支付均被 bad_debt_blocked 拦）
        if (loans.values.any { it.playerUuid == playerUuid && it.status == LoanStatus.BAD_DEBT }) return false
        if (CobbleMarketConfig.purpleCardApplyAsset > 0 && cashBalance < CobbleMarketConfig.purpleCardApplyAsset) return false
        if (CobbleMarketConfig.purpleCardApplyVolume > 0 &&
            (totalCountedVolume[playerUuid] ?: 0L) < CobbleMarketConfig.purpleCardApplyVolume
        ) return false
        if (CobbleMarketConfig.purpleCardApplyCredit > 0) {
            // 信用基础 = 无欠款公式值（勿用 creditLimitFor+debt 反推：欠款超基础时会被钳成欠款额，见 creditBaseFor 注释）
            if (creditBaseFor(playerUuid, now) < CobbleMarketConfig.purpleCardApplyCredit) return false
        }
        if (CobbleMarketConfig.purpleCardApplyDeposit > 0 &&
            netDepositBalance(playerUuid, now) < CobbleMarketConfig.purpleCardApplyDeposit
        ) return false
        if (CobbleMarketConfig.purpleCardApplyNoOverdue && loans.values.any {
                it.playerUuid == playerUuid && (it.status == LoanStatus.OVERDUE || it.status == LoanStatus.BAD_DEBT)
            }
        ) return false
        if (CobbleMarketConfig.purpleCardApplySeen > 0 && seenCount < CobbleMarketConfig.purpleCardApplySeen) return false
        if (CobbleMarketConfig.purpleCardApplyDex > 0 && dexCount < CobbleMarketConfig.purpleCardApplyDex) return false
        return true
    }

    /**
     * 自行申请黑卡资格校验：六项条件 + 硬条件「必须持有紫卡」（黑卡比紫卡高级）。
     * ⚠ 没有「额度要求」——持卡者额度 = 紫卡固定额度、不会再变（2026-10-28 移除）。
     * 资产/消费/额度/存款/无逾期/图鉴遇见/图鉴捕捉门槛与紫卡同构（存款 = 净存款），用黑卡配置。
     */
    fun isBlackCardEligible(playerUuid: UUID, cashBalance: Long, seenCount: Int, dexCount: Int, now: Long): Boolean {
        if (blackCardHolders.contains(playerUuid)) return false
        // 硬条件：必须先持有紫卡
        if (!purpleCardHolders.contains(playerUuid)) return false
        // 坏账硬拦截：同紫卡（不受 applyNoOverdue 开关影响）
        if (loans.values.any { it.playerUuid == playerUuid && it.status == LoanStatus.BAD_DEBT }) return false
        if (CobbleMarketConfig.blackCardApplyAsset > 0 && cashBalance < CobbleMarketConfig.blackCardApplyAsset) return false
        if (CobbleMarketConfig.blackCardApplyVolume > 0 &&
            (totalCountedVolume[playerUuid] ?: 0L) < CobbleMarketConfig.blackCardApplyVolume
        ) return false
        // ⚠ 没有「额度要求」：硬条件已要求持有紫卡，而持卡者额度 = 紫卡固定额度、不会再变
        //   ⇒ 该项要么恒满足、要么恒不满足，没有筛选意义（2026-10-28 用户拍板移除）
        if (CobbleMarketConfig.blackCardApplyDeposit > 0 &&
            netDepositBalance(playerUuid, now) < CobbleMarketConfig.blackCardApplyDeposit
        ) return false
        if (CobbleMarketConfig.blackCardApplyNoOverdue && loans.values.any {
                it.playerUuid == playerUuid && (it.status == LoanStatus.OVERDUE || it.status == LoanStatus.BAD_DEBT)
            }
        ) return false
        if (CobbleMarketConfig.blackCardApplySeen > 0 && seenCount < CobbleMarketConfig.blackCardApplySeen) return false
        if (CobbleMarketConfig.blackCardApplyDex > 0 && dexCount < CobbleMarketConfig.blackCardApplyDex) return false
        return true
    }

    // ── 活期存款（批次 7.5：存钱进池吃利息，取款池出；利息从池出，池负照发=服主兜底） ──

    /**
     * 距上次结算的利息（实算）：本金 × 日息 × 实际时长占比；调用方结算后刷新基准。
     *
     * ⚠ 必须按实际时长比例算，不能改成「除以一天取整天数」：
     * 存取都会把 lastSettleAt 重置为 now，取整天数会把不满一天的零头直接丢掉 ——
     * 玩家存 23 小时 59 分与存 1 分钟收益相同（都是 0），频繁存取的玩家永远拿不到利息。
     * 同理 elapsed 与 DAY_MS_LONG 都要先转 Double，否则整数除法会截断成 0。
     */
    fun depositInterest(uuid: UUID, now: Long): Long {
        val account = deposits[uuid] ?: return 0
        val elapsed = (now - account.lastSettleAt).coerceAtLeast(0L)
        return Math.round(
            account.principal.toDouble() * CobbleMarketConfig.dailyDepositRate *
                (elapsed.toDouble() / LoanRecord.DAY_MS_LONG.toDouble())
        )
    }

    /** 存款余额（本金 + 未结算利息；界面展示用，不改状态） */
    fun getDepositBalance(uuid: UUID, now: Long): Long =
        deposits[uuid]?.let { it.principal + depositInterest(uuid, now) } ?: 0L

    /**
     * 净存款 = 活期存款余额 − 未还欠款（不含坏账）；卡片申请「存款余额」门槛用（防借钱包装资产）。
     * 欠款口径与 sendCreditInfo 的 debt 一致（非 CLOSED/BAD_DEBT 的剩余本金）。
     */
    fun netDepositBalance(uuid: UUID, now: Long): Long {
        val debt = getLoansByPlayer(uuid)
            .filter { it.status != LoanStatus.CLOSED && it.status != LoanStatus.BAD_DEBT }
            .sumOf { it.remainingPrincipal.toLong() }
        return (getDepositBalance(uuid, now) - debt).coerceAtLeast(0L)
    }

    /** 存款：本金 +N 并先结算既有利息入本金；刷新结算基准 */
    fun depositMoney(uuid: UUID, amount: Long, now: Long): Long {
        val settled = deposits[uuid]?.principal ?: 0L
        val interest = depositInterest(uuid, now)
        deposits[uuid] = DepositAccount(settled + interest + amount, now)
        markDirty()
        return deposits[uuid]!!.principal
    }

    /** 取款结算：利息先入账，取出 take（≤ 总额）；返回 (本金部分, 利息部分)；剩余记为新本金并刷新基准 */
    fun withdrawMoney(uuid: UUID, amount: Long, now: Long): Pair<Long, Long> {
        val account = deposits[uuid] ?: return 0L to 0L
        val interest = depositInterest(uuid, now)
        val total = account.principal + interest
        val take = amount.coerceAtMost(total)
        val interestPart = minOf(take, interest)
        val principalPart = take - interestPart
        val remaining = total - take
        if (remaining > 0) {
            deposits[uuid] = DepositAccount(remaining, now)
        } else {
            deposits.remove(uuid)
        }
        markDirty()
        return principalPart to interestPart
    }

    /** 全服存款总额（OP 面板展示用） */
    fun getTotalDeposits(): Long = deposits.values.sumOf { it.principal }

    // ── 全服累计成交额（仅入口界面展示，不参与任何金融计算） ──

    fun getTotalTradingVolume(): Long = totalTradingVolume

    fun addTradingVolume(amount: Long) {
        if (amount <= 0) return
        totalTradingVolume += amount
        markDirty()
    }

    // ── IP 记录（防刷，30 天窗口） ──

    fun recordIp(playerUuid: UUID, ip: String, now: Long) {
        val list = ipHistory.getOrPut(playerUuid) { mutableListOf() }
        list.removeAll { now - it.at > IP_WINDOW_MS }
        list.add(IpEntry(ip, now))
        markDirty()
    }

    fun getIpEntries(playerUuid: UUID, now: Long): List<IpEntry> {
        val list = ipHistory[playerUuid] ?: return emptyList()
        return list.filter { now - it.at <= IP_WINDOW_MS }
    }

    // ── 成交记录 + 额度计算 ──

    /**
     * 记录一笔成交（买入方视角，额度只算买入方——借贷对应「花钱的能力」）。
     * 防刷四层在成交时快照判定：
     * 1. 借贷来源（loanFunded，喵喵支付垫付）或买家当时有未结清贷款 → 全额不计（防借→买→额度涨→再借循环）
     * 2. 30 天内同一买卖对已达 MAX_SAME_PAIR_TRADES 笔 → 该笔不计
     * 3. 买卖双方同 IP（买家非 OP）→ 计入额 ×0.9
     * 4. 单笔计入额上限 tradeCountedCap（默认 20 万，0 = 不限制）→ 单笔计入额再封顶
     *    （防「300 万一笔普通精灵球对刷」把额度刷上去；在前三层算完之后封顶）
     * 全服累计成交额不受防刷影响（仅入口展示用）。顺带记录双方 IP（在线才记）。
     */
    fun recordTrade(
        server: MinecraftServer,
        buyerUuid: UUID,
        sellerUuid: UUID,
        amount: Long,
        now: Long,
        loanFunded: Boolean = false
    ) {
        if (amount <= 0) return
        addTradingVolume(amount)
        val buyer = server.playerManager.getPlayer(buyerUuid)
        val seller = server.playerManager.getPlayer(sellerUuid)
        if (buyer != null) {
            getPlayerIp(buyer)?.let { recordIp(buyerUuid, it, now) }
        }
        if (seller != null) {
            getPlayerIp(seller)?.let { recordIp(sellerUuid, it, now) }
        }
        val list = tradeRecords.getOrPut(buyerUuid) { mutableListOf() }
        // 交易对检测窗口/笔数可配（服主调防刷强度；与额度公式的「近30天交易额」窗口无关）
        val pairWindowMs = CobbleMarketConfig.tradePairWindowDays * LoanRecord.DAY_MS_LONG
        list.removeAll { now - it.at > pairWindowMs }
        val pairCount = list.count { it.counterpartyUuid == sellerUuid }
        val hasOpenLoan = loans.values.any { it.playerUuid == buyerUuid && it.status != LoanStatus.CLOSED }
        val buyerIsOwner = MarketPermissions.isServerOwner(buyer)
        val buyerIp = latestIpOf(buyerUuid, now)
        val sameIp = !buyerIsOwner && buyerIp != null && buyerIp == latestIpOf(sellerUuid, now)
        val rawCounted = when {
            loanFunded || hasOpenLoan -> 0L
            pairCount >= CobbleMarketConfig.tradePairMaxTrades -> 0L
            sameIp -> amount * 9 / 10
            else -> amount
        }
        // 单笔计入额上限（0 = 不限制）：放在同 IP ×0.9 之后封顶（封的是最终计入额）
        val countedCap = CobbleMarketConfig.tradeCountedCap
        val counted = if (countedCap > 0L) rawCounted.coerceAtMost(countedCap) else rawCounted
        list.add(TradeRecord(amount, now, sellerUuid, counted))
        totalCountedVolume[buyerUuid] = (totalCountedVolume[buyerUuid] ?: 0L) + counted
        markDirty()
    }

    /** 30 天内最近一次 IP（无记录返回 null） */
    private fun latestIpOf(uuid: UUID, now: Long): String? =
        getIpEntries(uuid, now).maxByOrNull { it.at }?.ip

    /**
     * 同 IP 未结清欠款总和（防同 IP 多小号分散借款转给主账号）：
     * 30 天窗口内记录过该 IP 的所有玩家，其未结清贷款（CLOSED 除外）剩余本金之和。
     * 遍历 ipHistory 反查（借款为低频操作且有节流，性能无压力）。
     */
    fun debtByIp(ip: String, now: Long): Long {
        val debtors = ipHistory.entries
            .filter { (_, entries) -> entries.any { it.ip == ip && now - it.at <= IP_WINDOW_MS } }
            .map { it.key }
            .toSet()
        return loans.values
            .filter { it.playerUuid in debtors && it.status != LoanStatus.CLOSED && it.status != LoanStatus.BAD_DEBT }
            .sumOf { it.remainingPrincipal.toLong() }
    }

    /**
     * 可用额度（信用卡模型，2026-09-02 拍板）：
     * 信用基础 = max(近30天计入额×recent30Weight + 历史累计计入额×historyWeight, min)；
     * 可用额度 = max(0, 信用基础 − 未还欠款全额)，钳 max。
     * 欠款 = 未结清贷款（CLOSED/BAD_DEBT 除外）剩余本金之和——现金贷与消费贷（喵喵支付）共享同一额度池，
     * 借多少扣多少、还清即恢复；交易额加权自动适配服务器通胀水平（欠款系数 debtWeight 已废弃）。
     */
    /**
     * 无欠款信用基础（申请条件「额度要求」与界面进度显示的口径；不含欠款扣减、不钳 max）。
     * ⚠ 勿用 creditLimitFor + debt 反推：欠款超基础时 creditLimitFor 被 coerceAtLeast(0) 钳成 0，
     * 反推结果 = 欠款额（欠得越多门槛越容易过）；基础减欠款超 max 时反推 = max+debt 同样虚高。
     */
    fun creditBaseFor(playerUuid: UUID, now: Long): Long {
        // 喵喵黑卡持有者：信用基础 = 黑卡配置固定值
        if (isBlackCardHolder(playerUuid)) {
            return CobbleMarketConfig.blackCardCreditLimit
        }
        // 喵喵紫卡持有者：信用基础 = 紫卡配置固定值
        if (isPurpleCardHolder(playerUuid)) {
            return CobbleMarketConfig.purpleCardCreditLimit
        }
        // 普通玩家：交易额加权公式（近30天与历史，冷却期不计入），钳 min
        val cooldownMs = CobbleMarketConfig.creditLimitCooldownHours * 60L * 60 * 1000
        val recent = tradeRecords[playerUuid]
            ?.filter { now - it.at > cooldownMs && now - it.at <= TRADE_WINDOW_MS }
            ?.sumOf { it.countedAmount } ?: 0L
        // history 同步冷却：扣除冷却期内计入的成交额（否则对刷者经 history×0.1 冷却期内即可借，冷却形同虚设）
        val cooldownPending = tradeRecords[playerUuid]
            ?.filter { now - it.at <= cooldownMs }
            ?.sumOf { it.countedAmount } ?: 0L
        val history = ((totalCountedVolume[playerUuid] ?: 0L) - cooldownPending).coerceAtLeast(0L)
        // Long×Double → Double 实算后四舍五入（金额一律 Long 的钳制前形态）
        return Math.round(
            recent * CobbleMarketConfig.creditLimitRecent30Weight +
                history * CobbleMarketConfig.creditLimitHistoryWeight
        ).coerceAtLeast(CobbleMarketConfig.creditLimitMin)
    }

    /**
     * 未还欠款（未结清贷款剩余本金之和；CLOSED / BAD_DEBT 除外）——现金贷与消费贷共享同一额度池。
     * ⚠ [creditLimitFor] 与 [setCreditLimitTarget] 都读它：**欠款口径只有这一处**，
     *   别在别处再写一遍（「两处各自算同一个量」是本项目的老坑）。
     */
    fun debtOf(playerUuid: UUID): Long = loans.values
        .filter { it.playerUuid == playerUuid && it.status != LoanStatus.CLOSED && it.status != LoanStatus.BAD_DEBT }
        .sumOf { it.remainingPrincipal.toLong() }

    /**
     * 把某人的**可用额度设成** [target]（金融管理界面的「调整额度」）：
     * 反算修正量 `delta = target + 欠款 − 公式 base`。
     *
     * ⚠ 反算用的是**同一个模型**（`creditLimitFor` 的 `base + 修正 − 欠款`）—— 在这里算一次就够，
     *   调用方别再算一遍。
     * ⚠ 目标最终仍受 `0..creditLimitMax` 钳制（max 是服主给全服定的上限）⇒ 返回的是**落下的修正量**，
     *   调用方若要回报"实际设成了多少"，回读 `creditLimitFor`。
     * @return 实际写入的修正量（0 = 清掉了那条修正）
     */
    fun setCreditLimitTarget(playerUuid: UUID, target: Long, now: Long): Long {
        val delta = target + debtOf(playerUuid) - creditBaseFor(playerUuid, now)
        setCreditAdjust(playerUuid, delta)
        return delta
    }

    fun creditLimitFor(playerUuid: UUID, now: Long): Long = creditLimitWithDebt(playerUuid, now, debtOf(playerUuid))

    /**
     * 可用额度的**唯一算式**（[creditLimitFor] 与 [creditLimitRank] 共用）。
     *
     * ⚠⭐ 欠款由调用方传进来：`debtOf` 是**扫全表贷款**（CLOSED 还留 90 天，老服几千条）
     *   ⇒ 排行那种"给全服每个人算一遍"的场景必须先归一次表，否则就是 O(N×M)。
     *   ⇒ 算式收在这里一处，两个入口都别自己重写（「两处各自算同一个量」是本项目的老坑）。
     */
    private fun creditLimitWithDebt(playerUuid: UUID, now: Long, debt: Long): Long {
        // 喵喵黑卡持有者：额度 = 黑卡配置固定值 − 欠款（高级卡覆盖紫卡；不受公式/上下限钳制）
        if (isBlackCardHolder(playerUuid)) {
            return (CobbleMarketConfig.blackCardCreditLimit - debt).coerceAtLeast(0L)
        }
        // 喵喵紫卡持有者：额度 = 配置固定值 − 欠款（不受公式/上下限钳制）
        if (isPurpleCardHolder(playerUuid)) {
            return (CobbleMarketConfig.purpleCardCreditLimit - debt).coerceAtLeast(0L)
        }
        // 普通玩家：公式 base **+ 人工修正量** − 欠款。
        // ⚠ 修正叠加在公式之上（不是改写公式结果）；修正负得够多 ⇒ 结果被 coerceAtLeast(0) 钳成 0
        //   ⇒ 金融管理那边的「清零额度」是可达的；正修正同样受 creditLimitMax 钳制（max 是服主给全服定的上限）
        return (creditBaseFor(playerUuid, now) + getCreditAdjust(playerUuid) - debt)
            .coerceAtLeast(0L).coerceAtMost(CobbleMarketConfig.creditLimitMax)
    }

    // ── NBT ──

    override fun writeNbt(nbt: NbtCompound, registryLookup: RegistryWrapper.WrapperLookup): NbtCompound {
        nbt.putLong("reservePool", reservePool)
        nbt.putLong("nextLoanId", nextLoanId)
        nbt.putLong("totalTradingVolume", totalTradingVolume)
        val loanList = NbtList()
        loans.values.forEach { record ->
            val c = NbtCompound()
            c.putLong("id", record.id)
            c.putUuid("uuid", record.playerUuid)
            c.putString("name", record.playerName)
            c.putLong("principal", record.principal)
            c.putInt("periodsTotal", record.periodsTotal)
            c.putInt("periodsPaid", record.periodsPaid)
            c.putLong("createdAt", record.createdAt)
            c.putLong("lastRepayAt", record.lastRepayAt)
            c.putDouble("dailyRate", record.dailyRate)
            c.putString("source", record.source.name)
            c.putString("status", record.status.name)
            c.putInt("dueReminded", record.dueRemindedPeriods)
            loanList.add(c)
        }
        nbt.put("loans", loanList)
        val ipList = NbtList()
        ipHistory.forEach { (uuid, entries) ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            val sub = NbtList()
            entries.forEach { e ->
                val ec = NbtCompound()
                ec.putString("ip", e.ip)
                ec.putLong("at", e.at)
                sub.add(ec)
            }
            c.put("entries", sub)
            ipList.add(c)
        }
        nbt.put("ipHistory", ipList)
        val tradeList = NbtList()
        tradeRecords.forEach { (uuid, entries) ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            val sub = NbtList()
            entries.forEach { e ->
                val ec = NbtCompound()
                ec.putLong("amount", e.amount)
                ec.putLong("at", e.at)
                ec.putUuid("counterparty", e.counterpartyUuid)
                ec.putLong("counted", e.countedAmount)
                sub.add(ec)
            }
            c.put("entries", sub)
            tradeList.add(c)
        }
        nbt.put("tradeRecords", tradeList)
        val volumeList = NbtList()
        totalCountedVolume.forEach { (uuid, v) ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            c.putLong("volume", v)
            volumeList.add(c)
        }
        nbt.put("totalCountedVolume", volumeList)
        val depositList = NbtList()
        deposits.forEach { (uuid, account) ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            c.putLong("principal", account.principal)
            c.putLong("lastSettleAt", account.lastSettleAt)
            depositList.add(c)
        }
        nbt.put("deposits", depositList)
        val cardList = NbtList()
        purpleCardHolders.forEach { uuid ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            c.putLong("addedAt", purpleCardAddedAt[uuid] ?: 0L)
            cardList.add(c)
        }
        nbt.put("purpleCards", cardList)
        val blackList = NbtList()
        blackCardHolders.forEach { uuid ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            c.putLong("addedAt", blackCardAddedAt[uuid] ?: 0L)
            blackList.add(c)
        }
        nbt.put("blackCards", blackList)
        // ── 金融管理（禁止借款名单 / 人工额度修正）──
        // ⚠ 两条都**新开 NBT 键**（不去动上面任何已有结构）⇒ 旧档读不到 = 空名单 / 无修正，
        //   天然向后兼容，**不需要迁移分支**（项目铁律：新数据开新键）
        val blockList = NbtList()
        loanBlocks.values.forEach { e ->
            val c = NbtCompound()
            c.putUuid("uuid", e.playerUuid)
            c.putString("name", e.playerName)
            c.putString("by", e.blockedBy)
            c.putLong("at", e.blockedAt)
            e.expiresAt?.let { c.putLong("expiresAt", it) }
            c.putString("reason", e.reason)
            blockList.add(c)
        }
        nbt.put("loanBlocks", blockList)
        // 卡片申请禁令（2026-10-28）：**新 NBT 键** ⇒ 旧档读不到 = 空名单，不需要迁移
        val cardBlockList = NbtList()
        cardApplyBlocks.values.forEach { e ->
            val c = NbtCompound()
            c.putUuid("uuid", e.playerUuid)
            c.putString("kind", e.cardKind)
            c.putString("name", e.playerName)
            c.putString("by", e.blockedBy)
            c.putLong("at", e.blockedAt)
            e.expiresAt?.let { c.putLong("expiresAt", it) }
            c.putString("reason", e.reason)
            cardBlockList.add(c)
        }
        nbt.put("cardApplyBlocks", cardBlockList)
        val adjustList = NbtList()
        creditAdjust.forEach { (uuid, delta) ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            c.putLong("delta", delta)
            adjustList.add(c)
        }
        nbt.put("creditAdjust", adjustList)
        return nbt
    }

    companion object {
        private const val IP_WINDOW_MS = 30L * 24 * 60 * 60 * 1000
        /** 成交额窗口（额度公式近30天项） */
        private const val TRADE_WINDOW_MS = 30L * 24 * 60 * 60 * 1000

        private val TYPE = PersistentState.Type(
            { FinanceState() },
            { nbt, _ ->
                FinanceState().apply {
                    reservePool = nbt.getLong("reservePool")
                    nextLoanId = nbt.getLong("nextLoanId").coerceAtLeast(1)
                    totalTradingVolume = nbt.getLong("totalTradingVolume")
                    nbt.getList("loans", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            val record = LoanRecord(
                                id = c.getLong("id"),
                                playerUuid = c.getUuid("uuid"),
                                playerName = c.getString("name"),
                                principal = c.getLong("principal"),
                                periodsTotal = c.getInt("periodsTotal"),
                                periodsPaid = c.getInt("periodsPaid"),
                                createdAt = c.getLong("createdAt"),
                                lastRepayAt = c.getLong("lastRepayAt"),
                                dailyRate = c.getDouble("dailyRate"),
                                source = try { LoanSource.valueOf(c.getString("source")) } catch (_: Exception) { LoanSource.COUNTER },
                                status = try { LoanStatus.valueOf(c.getString("status")) } catch (_: Exception) { LoanStatus.ACTIVE },
                                dueRemindedPeriods = c.getInt("dueReminded")
                            )
                            loans[record.id] = record
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted finance loan entry: {}", e.message)
                        }
                    }
                    nbt.getList("ipHistory", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            val list = mutableListOf<IpEntry>()
                            c.getList("entries", NbtList.COMPOUND_TYPE.toInt()).forEach { sub ->
                                val ec = sub as NbtCompound
                                list.add(IpEntry(ec.getString("ip"), ec.getLong("at")))
                            }
                            ipHistory[c.getUuid("uuid")] = list
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted finance ip entry: {}", e.message)
                        }
                    }
                    nbt.getList("tradeRecords", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            val list = mutableListOf<TradeRecord>()
                            c.getList("entries", NbtList.COMPOUND_TYPE.toInt()).forEach { sub ->
                                val ec = sub as NbtCompound
                                list.add(
                                    TradeRecord(
                                        amount = ec.getLong("amount"),
                                        at = ec.getLong("at"),
                                        counterpartyUuid = ec.getUuid("counterparty"),
                                        countedAmount = ec.getLong("counted")
                                    )
                                )
                            }
                            tradeRecords[c.getUuid("uuid")] = list
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted finance trade entry: {}", e.message)
                        }
                    }
                    nbt.getList("totalCountedVolume", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            totalCountedVolume[c.getUuid("uuid")] = c.getLong("volume")
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted finance volume entry: {}", e.message)
                        }
                    }
                    nbt.getList("deposits", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            deposits[c.getUuid("uuid")] = DepositAccount(c.getLong("principal"), c.getLong("lastSettleAt"))
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted finance deposit entry: {}", e.message)
                        }
                    }
                    nbt.getList("purpleCards", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            val uuid = c.getUuid("uuid")
                            purpleCardHolders.add(uuid)
                            purpleCardAddedAt[uuid] = c.getLong("addedAt")
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted finance purple card entry: {}", e.message)
                        }
                    }
                    nbt.getList("blackCards", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            val uuid = c.getUuid("uuid")
                            blackCardHolders.add(uuid)
                            blackCardAddedAt[uuid] = c.getLong("addedAt")
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted finance black card entry: {}", e.message)
                        }
                    }
                    // 金融管理：两条新键**缺了就是没有**（旧档天然走这里），逐条容错、损坏只 warn
                    nbt.getList("loanBlocks", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            val uuid = c.getUuid("uuid")
                            loanBlocks[uuid] = LoanBlockEntry(
                                playerUuid = uuid,
                                playerName = c.getString("name"),
                                blockedBy = c.getString("by"),
                                blockedAt = c.getLong("at"),
                                // 永久禁借 = 压根不写这个键（与 BanInfo 同款：空 = 永久）
                                expiresAt = if (c.contains("expiresAt")) c.getLong("expiresAt") else null,
                                reason = c.getString("reason")
                            )
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted loan block entry: {}", e.message)
                        }
                    }
                    // 卡片申请禁令（2026-10-28）：缺键 = 空（旧档天然走这里），逐条容错；
                    // 卡种只认 purple / black，认不出的条目直接跳过（不崩）
                    nbt.getList("cardApplyBlocks", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            val uuid = c.getUuid("uuid")
                            val kind = c.getString("kind")
                            if (kind != "purple" && kind != "black") return@forEach
                            cardApplyBlocks[cardBlockKey(uuid, kind)] = CardApplyBlockEntry(
                                playerUuid = uuid,
                                cardKind = kind,
                                playerName = c.getString("name"),
                                blockedBy = c.getString("by"),
                                blockedAt = c.getLong("at"),
                                expiresAt = if (c.contains("expiresAt")) c.getLong("expiresAt") else null,
                                reason = c.getString("reason")
                            )
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted card apply block entry: {}", e.message)
                        }
                    }
                    nbt.getList("creditAdjust", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            creditAdjust[c.getUuid("uuid")] = c.getLong("delta")
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn("Skipping corrupted credit adjust entry: {}", e.message)
                        }
                    }
                }
            },
            null
        )

        fun get(server: MinecraftServer): FinanceState =
            server.overworld.persistentStateManager.getOrCreate(TYPE, "${CobbleMarket.MOD_ID}_finance")
    }
}
