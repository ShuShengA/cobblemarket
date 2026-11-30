package com.shusheng.cobblemarket.client

import com.shusheng.cobblemarket.currency.ShopCardDiscount
import net.minecraft.client.gui.DrawContext
import net.minecraft.item.ItemStack
import net.minecraft.registry.Registries
import net.minecraft.util.Identifier

/**
 * **打折卡种图标**（紫电卡 / 金轮卡）—— 从 RP 商城购买确认窗原有的私有函数提出来的公共入口
 * （2026-11-30 抽奖店也要画「价格优惠」行，**照购买页的现成案例**，别各写一份）。
 *
 * 物品缺失时什么都不画（只是少了图标，行照旧显示）。
 */
fun drawShopCardIcon(context: DrawContext, card: String, x: Int, y: Int, size: Int) {
    if (card.isEmpty()) return
    val id = Identifier.of(
        "cobblemarket",
        if (card == ShopCardDiscount.CARD_BLACK) "meowth_black_card" else "meowth_purple_card"
    )
    val item = Registries.ITEM.get(id)
    if (item == net.minecraft.item.Items.AIR) return
    com.cobblemon.mod.common.client.render.renderScaledGuiItemIcon(
        itemStack = ItemStack(item),
        x = x.toDouble(),
        y = y.toDouble(),
        scale = size / 16.0,
        matrixStack = context.matrices
    )
}
