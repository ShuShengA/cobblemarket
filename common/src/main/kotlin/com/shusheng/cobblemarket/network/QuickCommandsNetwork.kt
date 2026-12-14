package com.shusheng.cobblemarket.network

import com.shusheng.cobblemarket.CobbleMarket
import com.shusheng.cobblemarket.platform.registerC2S
import com.shusheng.cobblemarket.platform.registerS2CType
import com.shusheng.cobblemarket.platform.sendToPlayer
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtList
import net.minecraft.network.PacketByteBuf
import net.minecraft.network.codec.PacketCodec
import net.minecraft.network.packet.CustomPayload
import net.minecraft.registry.RegistryWrapper
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.ServerPlayerEntity
import net.minecraft.world.PersistentState
import java.util.UUID

/**
 * 快速功能界面（按住快速展示键）里 ID 卡两侧 **8 个快捷指令槽**（1.4.2）。
 *
 * 2026-12-13 用户要求：指令原来只存客户端 `config/cobblemarket-client.json`，更新客户端 / 换设备就丢；
 * 现在改成**按玩家存服务端**（单人模式 = 世界存档，随世界走），客户端仍保留本地缓存兜底。
 *
 * 数据流（服务端权威 + 本地兜底 + 首登迁移）：
 * - 玩家上线：服务端下发 [QuickCommandsPayload]（`present` = 服务端有没有该玩家的记录）
 * - 客户端收到 `present = true` ⇒ 用服务端数据覆盖本地并落盘
 * - 客户端收到 `present = false` 且本地有绑定 ⇒ 上传本地（老玩家迁移，服务端保存后变 true）
 * - 玩家在界面上编辑 ⇒ 本地保存 + [SaveQuickCommandsPayload] 上传
 *
 * ⚠ 只存**文本**：名称与指令都是玩家自己的字符串，执行仍然是客户端 `sendCommand`
 *   （等价聊天框回车），**权限由服务端命令系统判定** —— 存在服务端不提升任何权限。
 * ⚠ 网络包改动 ⇒ **两端同版**（S2C 两步注册的坑见项目约定，本对象放在 common 的 register 里）。
 */

/** 槽位数量（与客户端 `ClientConfig.QUICK_COMMAND_SLOTS` 对齐） */
const val QUICK_COMMAND_SLOTS = 8

/** 按钮短名上限（字符数，中文也算 1 个） */
private const val NAME_MAX = 32

/** 指令长度上限（字符数） */
private const val COMMAND_MAX = 256

/** 一条快捷指令：名称（可空，空则按钮显示指令首词）+ 指令本体 */
class QuickCommandSlotData(val name: String = "", val command: String = "")

// ── C2S：保存该玩家的 8 个槽 ──

class SaveQuickCommandsPayload(val slots: List<QuickCommandSlotData?>) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<SaveQuickCommandsPayload>(CobbleMarket.id("save_quick_commands"))
        val CODEC: PacketCodec<PacketByteBuf, SaveQuickCommandsPayload> = PacketCodec.of(
            { p, b ->
                repeat(QUICK_COMMAND_SLOTS) { i -> b.writeQuickSlot(p.slots.getOrNull(i)) }
            },
            { b ->
                val list = ArrayList<QuickCommandSlotData?>(QUICK_COMMAND_SLOTS)
                repeat(QUICK_COMMAND_SLOTS) { list += b.readQuickSlot() }
                SaveQuickCommandsPayload(list)
            }
        )
    }
}

// ── S2C：上线下发该玩家的 8 个槽 ──

/**
 * [present] = 服务端是否有该玩家的记录（false = 从未保存过 ⇒ 客户端决定是否迁移本地上传）。
 * 槽位固定 8 个，空槽传 null。
 */
class QuickCommandsPayload(val present: Boolean, val slots: List<QuickCommandSlotData?>) : CustomPayload {
    override fun getId() = ID

    companion object {
        val ID = CustomPayload.Id<QuickCommandsPayload>(CobbleMarket.id("quick_commands"))
        val CODEC: PacketCodec<PacketByteBuf, QuickCommandsPayload> = PacketCodec.of(
            { p, b ->
                b.writeBoolean(p.present)
                repeat(QUICK_COMMAND_SLOTS) { i -> b.writeQuickSlot(p.slots.getOrNull(i)) }
            },
            { b ->
                val present = b.readBoolean()
                val list = ArrayList<QuickCommandSlotData?>(QUICK_COMMAND_SLOTS)
                repeat(QUICK_COMMAND_SLOTS) { list += b.readQuickSlot() }
                QuickCommandsPayload(present, list)
            }
        )
    }
}

/**
 * 写一个槽：boolean 表示是否存在 + 名称 + 指令。
 * ⚠ 写端先 `take` 到上限：客户端本地数据可能超长（手改配置 / 旧数据），
 *   `writeString` 超限会抛异常 ⇒ 在编码这一步就截断，服务端收到后再统一清洗。
 */
private fun PacketByteBuf.writeQuickSlot(slot: QuickCommandSlotData?) {
    if (slot == null) {
        writeBoolean(false)
        return
    }
    writeBoolean(true)
    writeString(slot.name.take(NAME_MAX), NAME_MAX)
    writeString(slot.command.take(COMMAND_MAX), COMMAND_MAX)
}

private fun PacketByteBuf.readQuickSlot(): QuickCommandSlotData? =
    if (!readBoolean()) null
    else QuickCommandSlotData(readString(NAME_MAX), readString(COMMAND_MAX))

/**
 * 服务端存档：按玩家 UUID 保存 8 个快捷指令槽。
 *
 * ⚠ **持久化 key 固定**（`cobblemarket_quick_commands`）—— 改名 = 已有玩家的指令丢档。
 * ⚠ 数据层铁律：新 NBT 键（`players`）只增不改；逐条容错，坏条目跳过并 warn，绝不整体抛异常。
 */
class QuickCommandState private constructor() : PersistentState() {

    /** UUID → 固定 8 槽（可含 null） */
    private val players = mutableMapOf<UUID, MutableList<QuickCommandSlotData?>>()

    /** null = 从未保存过（客户端据此决定是否迁移本地上传）；否则固定 8 槽 */
    fun slotsOf(uuid: UUID): List<QuickCommandSlotData?>? = players[uuid]

    fun setSlots(uuid: UUID, slots: List<QuickCommandSlotData?>) {
        players[uuid] = MutableList(QUICK_COMMAND_SLOTS) { i -> slots.getOrNull(i) }
        markDirty()
    }

    override fun writeNbt(nbt: NbtCompound, registryLookup: RegistryWrapper.WrapperLookup): NbtCompound {
        val list = NbtList()
        players.forEach { (uuid, slots) ->
            val c = NbtCompound()
            c.putUuid("uuid", uuid)
            val slotList = NbtList()
            slots.forEachIndexed { index, slot ->
                val e = NbtCompound()
                if (slot != null) {
                    e.putInt("i", index)
                    e.putString("name", slot.name)
                    e.putString("command", slot.command)
                }
                slotList.add(e)
            }
            c.put("slots", slotList)
            list.add(c)
        }
        nbt.put("players", list)
        return nbt
    }

    companion object {
        private val TYPE = PersistentState.Type(
            { QuickCommandState() },
            { nbt, _ ->
                QuickCommandState().apply {
                    nbt.getList("players", NbtList.COMPOUND_TYPE.toInt()).forEach { element ->
                        try {
                            val c = element as NbtCompound
                            if (!c.contains("uuid")) return@forEach
                            val uuid = c.getUuid("uuid") ?: return@forEach
                            val slots = MutableList<QuickCommandSlotData?>(QUICK_COMMAND_SLOTS) { null }
                            c.getList("slots", NbtList.COMPOUND_TYPE.toInt()).forEach { slotElement ->
                                try {
                                    val e = slotElement as NbtCompound
                                    if (e.contains("command")) {
                                        val index = e.getInt("i")
                                        if (index in 0 until QUICK_COMMAND_SLOTS) {
                                            slots[index] = QuickCommandSlotData(
                                                e.getString("name"),
                                                e.getString("command")
                                            )
                                        }
                                    }
                                } catch (e: Exception) {
                                    CobbleMarket.LOGGER.warn(
                                        "Skipping corrupted quick-command slot: {}", e.message
                                    )
                                }
                            }
                            players[uuid] = slots
                        } catch (e: Exception) {
                            CobbleMarket.LOGGER.warn(
                                "Skipping corrupted quick-command player entry: {}", e.message
                            )
                        }
                    }
                }
            },
            null
        )

        fun get(server: MinecraftServer): QuickCommandState =
            server.overworld.persistentStateManager.getOrCreate(
                TYPE, "${CobbleMarket.MOD_ID}_quick_commands"
            )
    }
}

object QuickCommandsNetwork {

    fun register() {
        registerS2CType(QuickCommandsPayload.ID, QuickCommandsPayload.CODEC)

        // ⚠ C2S 必须写在本函数体内：插到别处会编译通过但永不注册
        registerC2S(SaveQuickCommandsPayload.ID, SaveQuickCommandsPayload.CODEC) { payload, player ->
            val server = player.server
            server.execute {
                val sanitized = payload.slots.map { raw ->
                    val command = raw?.command?.let(::sanitizeText).orEmpty().take(COMMAND_MAX)
                    if (command.isEmpty()) null
                    else QuickCommandSlotData(
                        sanitizeText(raw!!.name).take(NAME_MAX),
                        command
                    )
                }
                QuickCommandState.get(server).setSlots(player.uuid, sanitized)
            }
        }
    }

    /** 玩家上线：下发他的 8 个槽（`present` 区分"有记录"与"从未保存过"） */
    fun sendTo(player: ServerPlayerEntity) {
        val slots = QuickCommandState.get(player.server).slotsOf(player.uuid)
        sendToPlayer(player, QuickCommandsPayload(slots != null, slots ?: emptyList()))
    }

    /**
     * 服务端清洗：去掉控制字符与 `§`（防格式注入 / UI 异常），再去首尾空白。
     * 名称允许为空（客户端按钮回退显示指令首词）；指令为空 = 空槽（调用方处理）。
     */
    private fun sanitizeText(raw: String): String =
        raw.filter { !it.isISOControl() && it != '§' }.trim()
}
