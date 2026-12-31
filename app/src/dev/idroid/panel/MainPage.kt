// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import dev.idroid.panel.ui.Item
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section

/** The settings' first page: the device that runs, the other pages, and the end of it all. */
internal class MainPage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_title

    override fun shown() = SystemDeletion.resume(a)

    override fun sections(): List<Section> = listOfNotNull(
        Section(listOf(RowItem(
            text(R.string.battery_warn_title), words(R.string.battery_settings_banner_detail), mark = Mark.WARNING,
        ) { Setup.requestBatteryUnrestricted(a) })).takeIf { BatteryPrompt.showSettingsBanner(Setup.batteryUnrestricted(a)) },
        Section(listOfNotNull(
            RowItem(device.name, "${device.system} ${device.version}", device.tile(), Mark.NEXT) { a.open(Pages.DEVICE) },
            page(Pages.MAC_DESKTOP),
        )),
        Section(listOfNotNull(
            page(Pages.DISPLAY),
            page(Pages.CONTROLS),
            page(Pages.APPS),
            page(Pages.HARDWARE),
            page(Pages.LANGUAGE, AppLanguage.summary(a)),
        )),
        Section(listOfNotNull(page(Pages.SUPPORT), page(Pages.ABOUT, UpdateCheck.currentVersion(a)))),
        Section(listOf(RowItem(
            "iDroid Ultra", "强制 120 帧 · Root 增强 · 隐私绿点 · 手势盾 · 机型伪装", mark = Mark.NEXT,
        ) { a.startActivity(android.content.Intent(a, UltraActivity::class.java)) })),
        Section(listOf(action(
            R.string.settings_shutdown_all, "kill stop power off 关机 停止 结束进程", danger = true, onClick = a::shutDownAll,
        ))),
    )

    private fun page(page: Pages, value: String? = null): Item? {
        val made = page.make(a)
        if (!made.available) return null
        return RowItem(text(made.title), icon = page.icon, mark = Mark.NEXT, value = value) { a.open(page) }
    }
}
