package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.UIInstance;
import com.biglybt.pif.ui.config.*;
import com.biglybt.pifimpl.local.ui.config.*; //TODO: Internal usage
import com.biglybt.ui.config.ConfigSectionImpl; //TODO: Internal usage

/** Allow-listed scalar preferences from ConfigSectionInterface*SWT. No SWT class is loaded. */
final class DesktopSection extends ConfigSectionImpl { //TODO: Internal usage
    DesktopSection(String id) {
        super(id, id.equals(ConfigSection.SECTION_INTERFACE) ? ConfigSection.SECTION_ROOT : ConfigSection.SECTION_INTERFACE, //TODO: Internal usage
                id.equals("interface.legacy") ? Parameter.MODE_ADVANCED : Parameter.MODE_BEGINNER); //TODO: Internal usage
    }

    private BooleanParameter toggle(String key, String label) {
        return add(new BooleanParameterImpl(key,label)); //TODO: Internal usage
    }

    @Override public void build() { //TODO: Internal usage
        setDefaultUITypesForAdd(UIInstance.UIT_SWT); //TODO: Internal usage
        switch (getConfigSectionID()) { //TODO: Internal usage
            case "style" -> {
                toggle("Show Status In Window Title","ConfigView.label.info.in.window.title"); //TODO: Internal usage
                toggle("Remember transfer bar location","ConfigView.label.transferbar.remember_location"); //TODO: Internal usage
                toggle("Transfer Bar Show Icon Area","label.show.icon.area"); //TODO: Internal usage
                var tray = toggle("Enable System Tray","ConfigView.section.interface.enabletray"); //TODO: Internal usage
                tray.addEnabledOnSelection(toggle("Close To Tray","ConfigView.label.closetotray")); //TODO: Internal usage
                tray.addEnabledOnSelection(toggle("Minimize To Tray","ConfigView.label.minimizetotray")); //TODO: Internal usage
                var tooltip = toggle("ui.systray.tooltip.enable","ConfigView.label.enableSystrayToolTip"); //TODO: Internal usage
                tray.addEnabledOnSelection(tooltip);
                tooltip.addEnabledOnSelection(toggle("ui.systray.tooltip.next.eta.enable","ConfigView.label.enableSystrayToolTipNextETA")); //TODO: Internal usage
                toggle("confirmationOnExit","ConfigView.section.style.confirmationOnExit"); //TODO: Internal usage
            }
            case "start" -> {
                toggle("ui.startfirst","ConfigView.label.StartUIBeforeCore").setMinimumRequiredUserMode(Parameter.MODE_ADVANCED); //TODO: Internal usage
                toggle("Show Splash","ConfigView.label.showsplash"); //TODO: Internal usage
                toggle("update.start","ConfigView.label.checkonstart"); //TODO: Internal usage
                toggle("update.periodic","ConfigView.label.periodiccheck"); //TODO: Internal usage
                toggle("update.autodownload","ConfigView.section.update.autodownload") //TODO: Internal usage
                        .addDisabledOnSelection(toggle("update.opendialog","ConfigView.label.opendialog")); //TODO: Internal usage
                toggle("update.anonymous","ConfigView.label.update.anonymous").setMinimumRequiredUserMode(Parameter.MODE_ADVANCED); //TODO: Internal usage
                toggle("Open Transfer Bar On Start","ConfigView.label.open_transfer_bar_on_start"); //TODO: Internal usage
                toggle("Start Minimized","ConfigView.label.startminimized"); //TODO: Internal usage
            }
            case "display" -> {
                toggle("Show Download Basket","ConfigView.section.style.showdownloadbasket"); //TODO: Internal usage
                toggle("suppress_file_download_dialog","ConfigView.section.interface.display.suppress.file.download.dialog"); //TODO: Internal usage
                toggle("Suppress File Move Dialog","ConfigView.section.interface.display.suppress.file.move.dialog"); //TODO: Internal usage
                toggle("Suppress Sharing Dialog","ConfigView.section.interface.display.suppress.sharing.dialog"); //TODO: Internal usage
                toggle("show_torrents_menu","Menu.show.torrent.menu"); //TODO: Internal usage
                toggle("mainwindow.search.history.enabled","search.history.enable"); //TODO: Internal usage
                toggle("Disable All Tooltips","ConfigView.section.style.disable.all.tt"); //TODO: Internal usage
                toggle("Tidy Close With Progress","ConfigView.section.style.tidy.close.with.progress"); //TODO: Internal usage
                toggle("IconBar.enabled","ConfigView.section.style.showiconbar"); //TODO: Internal usage
                toggle("IconBar.start.stop.separate","ConfigView.section.style.start.stop.separate"); //TODO: Internal usage
                toggle("Show Side Bar","sidebar.show"); //TODO: Internal usage
                toggle("Show Options In Side Bar","sidebar.show.options"); //TODO: Internal usage
                toggle("Show New In Side Bar","sidebar.show.new"); //TODO: Internal usage
                toggle("Show Downloading In Side Bar","sidebar.show.downloading"); //TODO: Internal usage
                toggle("Side Bar Hide Left Icon","sidebar.hide.icon"); //TODO: Internal usage
                toggle("Side Bar Indent Expanders","sidebar.indent.expanders"); //TODO: Internal usage
                toggle("Side Bar Compact View","sidebar.compact.view"); //TODO: Internal usage
                add(new IntParameterImpl("Side Bar Top Level Gap","sidebar.top.level.gap",0,5)); //TODO: Internal usage
                toggle("Status Area Show SR","ConfigView.section.style.status.show_sr"); //TODO: Internal usage
                toggle("Status Area Show NAT","ConfigView.section.style.status.show_nat"); //TODO: Internal usage
                toggle("Status Area Show DDB","ConfigView.section.style.status.show_ddb"); //TODO: Internal usage
                toggle("Status Area Show IPF","ConfigView.section.style.status.show_ipf"); //TODO: Internal usage
                toggle("Status Area Show NI","label.quick.net.info"); //TODO: Internal usage
                toggle("status.rategraphs","ConfigView.section.style.status.show_rategraphs"); //TODO: Internal usage
                toggle("config.style.useSIUnits","ConfigView.section.style.useSIUnits"); //TODO: Internal usage
                toggle("config.style.forceSIValues","ConfigView.section.style.forceSIValues"); //TODO: Internal usage
                toggle("config.style.useUnitsRateBits","ConfigView.section.style.useUnitsRateBits"); //TODO: Internal usage
                toggle("config.style.doNotUseGB","ConfigView.section.style.doNotUseGB"); //TODO: Internal usage
                toggle("config.style.dataStatsOnly","ConfigView.section.style.dataStatsOnly"); //TODO: Internal usage
                toggle("config.style.separateProtDataStats","ConfigView.section.style.separateProtDataStats"); //TODO: Internal usage
                add(new IntParameterImpl("Refresh When Inactive","ConfigView.section.style.inactiveUpdate",1,Integer.MAX_VALUE)); //TODO: Internal usage
            }
            case "tables" -> {
                add(new IntParameterImpl("Graphics Update","ConfigView.section.style.graphicsUpdate",1,Integer.MAX_VALUE),Parameter.MODE_INTERMEDIATE); //TODO: Internal usage
                toggle("Table.sort.intuitive","ConfigView.section.table.sort.intuitive"); //TODO: Internal usage
                toggle("Table.filter.confusable","ConfigView.section.table.filter.confusable"); //TODO: Internal usage
                toggle("NameColumn.showProgramIcon","ConfigView.section.style.showProgramIcon"); //TODO: Internal usage
                toggle("Table.extendedErase","ConfigView.section.style.extendedErase"); //TODO: Internal usage
                toggle("Table Header Gradient Fill","ConfigView.section.style.header.gradient"); //TODO: Internal usage
                toggle("Table.tooltip.disable","ConfigView.section.table.disable.tooltips") //TODO: Internal usage
                        .addDisabledOnSelection(toggle("Table.tooltip.truncate","ConfigView.section.table.truncate.tooltips")); //TODO: Internal usage
                toggle("Library.ShowTitle","menu.show.title"); //TODO: Internal usage
                toggle("Table.useTree","ConfigView.section.style.useTree"); //TODO: Internal usage
                toggle("Library.EnableSimpleView","ConfigView.section.style.EnableSimpleView"); //TODO: Internal usage
                toggle("Library.ShowTabsInTorrentView","ConfigView.section.style.ShowTabsInTorrentView"); //TODO: Internal usage
                toggle("Library.showFancyMenu","ConfigView.section.style.ShowFancyMenu"); //TODO: Internal usage
                add(new IntParameterImpl("Search Subs Row Height","ConfigView.section.style.searchsubs.row.height",16,64)); //TODO: Internal usage
            }
            case "color" -> {
                add(new ColorParameterImpl("Color Scheme","ConfigView.section.color")).setSuffixLabelKey("restart.required.for.some"); //TODO: Internal usage
                toggle("Gradient Fill Selection","ConfigView.section.style.gradient.selection"); //TODO: Internal usage
                toggle("Dark Table Colors","ConfigView.section.style.dark.tables"); //TODO: Internal usage
                toggle("Dark Misc Colors","ConfigView.section.style.dark.misc"); //TODO: Internal usage
            }
            case "interface.alerts" -> {
                toggle("Request Attention On New Download","ConfigView.label.dl.add.req.attention"); //TODO: Internal usage
                toggle("Activate Window On External Download","ConfigView.label.show.win.on.add"); //TODO: Internal usage
                toggle("Reduce Auto Activate Window","ConfigView.label.reduce.auto.activate"); //TODO: Internal usage
                toggle("Popup Download Added","ConfigView.label.popupdownloadadded"); //TODO: Internal usage
                toggle("Popup Download Finished","ConfigView.label.popupdownloadfinished"); //TODO: Internal usage
                toggle("Popup Download Error","ConfigView.label.popupdownloaderror"); //TODO: Internal usage
                toggle("Popup Check Complete","ConfigView.label.popupdownloadchecked"); //TODO: Internal usage
                toggle("Popup File Finished","ConfigView.label.popupfilefinished"); //TODO: Internal usage
                toggle("GUI_SWT_DisableAlertSliding","ConfigView.section.style.disableAlertSliding"); //TODO: Internal usage
                toggle("Show Timestamp For Alerts","ConfigView.label.popup.timestamp"); //TODO: Internal usage
                add(new IntParameterImpl("Message Popup Autoclose in Seconds","ConfigView.label.popup.autohide",0,86400)); //TODO: Internal usage
            }
            case "interface.legacy" -> {
                setDefaultUserModeForAdd(Parameter.MODE_ADVANCED); //TODO: Internal usage
                toggle("GUI_SWT_bOldSpeedMenu","ConfigView.label.use_old_speed_menus"); //TODO: Internal usage
                toggle("useCustomTab","ConfigView.section.style.useCustomTabs") //TODO: Internal usage
                        .addEnabledOnSelection(toggle("GUI_SWT_bFancyTab","ConfigView.section.style.useFancyTabs")); //TODO: Internal usage
            }
        }
    }
}
