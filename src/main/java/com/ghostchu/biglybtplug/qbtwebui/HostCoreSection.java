package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.config.Parameter;
import com.biglybt.ui.config.*; //TODO: Internal usage
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * The PIF exposes plugin models only. Own private instances of the non-SWT sections,
 * never build or dispose a section belonging to the desktop's ConfigView.
 */
final class HostCoreSection implements AutoCloseable {
    private final BaseConfigSection model; //TODO: Internal usage
    final String id, parent;
    final int mode;
    private Locale locale;
    private volatile boolean rebuild;
    private long lastUse;

    private HostCoreSection(BaseConfigSection model) { //TODO: Internal usage
        this.model = model; //TODO: Internal usage
        id = model.getConfigSectionID(); //TODO: Internal usage
        parent = model.getParentSectionID(); //TODO: Internal usage
        mode = model.getMinUserMode(); //TODO: Internal usage
        model.setRebuildRunner(ignored -> rebuild = true); //TODO: Internal usage
    }

    static List<HostCoreSection> create() {
        return List.of(
                new HostCoreSection(new ConfigSectionMode()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionStartShutdown()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionBackupRestore()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionConnection()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionConnectionProxy()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionConnectionAdvanced()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionConnectionEncryption()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionConnectionDNS()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTransfer()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTransferAutoSpeedSelect()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTransferAutoSpeedClassic()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTransferAutoSpeedV2()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTransferLAN()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionFile()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionFileMove()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionFileTorrents()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionFileTorrentsDecoding()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionFilePerformance()), //TODO: Internal usage
                new HostCoreSection(new DesktopSection("style")), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionInterfaceLanguage()), //TODO: Internal usage
                new HostCoreSection(new DesktopSection("start")), //TODO: Internal usage
                new HostCoreSection(new DesktopSection("display")), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionInterfaceTags()), //TODO: Internal usage
                new HostCoreSection(new DesktopSection("tables")), //TODO: Internal usage
                new HostCoreSection(new DesktopSection("color")), //TODO: Internal usage
                new HostCoreSection(new DesktopSection("interface.alerts")), //TODO: Internal usage
                new HostCoreSection(new DesktopSection("interface.legacy")), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionIPFilter()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionPlugins()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionStats()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTracker()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTrackerClient()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionTrackerServer()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionSecurity()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionSharing()), //TODO: Internal usage
                new HostCoreSection(new ConfigSectionLogging()) //TODO: Internal usage
        );
    }

    String nameKey() { return model.getSectionNameKey(); } //TODO: Internal usage
    Parameter[] open(Locale current) {
        if (rebuild || !current.equals(locale)) close();
        lastUse = System.nanoTime();
        if (!model.isBuilt()) { //TODO: Internal usage
            locale = current;
            rebuild = false;
            try {
                model.build(); //TODO: Internal usage
                model.postBuild(); //TODO: Internal usage
            } catch (RuntimeException | LinkageError e) {
                model.deleteConfigSection(); //TODO: Internal usage
                throw e;
            }
        }
        return model.getParamArray(); //TODO: Internal usage
    }

    void save() { model.saveConfigSection(); } //TODO: Internal usage

    void expire() {
        if (System.nanoTime() - lastUse > TimeUnit.MINUTES.toNanos(2)) close();
    }

    @Override public void close() {
        if (model.isBuilt()) model.deleteConfigSection(); //TODO: Internal usage
    }
}
