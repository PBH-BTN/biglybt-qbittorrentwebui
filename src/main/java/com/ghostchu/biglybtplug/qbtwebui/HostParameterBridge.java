package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.config.*;
import com.biglybt.core.config.COConfigurationManager; //TODO: Internal usage
import com.biglybt.pifimpl.local.ui.config.ActionParameterImpl; //TODO: Internal usage
import com.biglybt.pifimpl.local.ui.config.ColorParameterImpl; //TODO: Internal usage
import com.biglybt.pifimpl.local.ui.config.FileParameterImpl; //TODO: Internal usage
import com.biglybt.pifimpl.local.ui.config.ParameterGroupImpl; //TODO: Internal usage
import com.biglybt.pifimpl.local.ui.config.ParameterImpl; //TODO: Internal usage
import com.biglybt.pifimpl.local.ui.config.StringParameterImpl; //TODO: Internal usage

import java.util.List;
import java.util.Locale;

/** The PIF exposes setters for some presentation attributes but no corresponding getters. */
final class HostParameterBridge {
    private HostParameterBridge() {}

    static Parameter parent(Parameter p) {
        if (p instanceof ParameterGroupImpl group && group.getTabFolder() != null) //TODO: Internal usage
            return group.getTabFolder(); //TODO: Internal usage
        return p instanceof ParameterImpl impl ? impl.getGroup() : null; //TODO: Internal usage
    }

    static Parameter[] children(Parameter p) {
        if (p instanceof ParameterTabFolder tabs) return tabs.getGroups();
        if (p instanceof ParameterGroupImpl group) return group.getParameters(); //TODO: Internal usage
        return null;
    }

    static List<Parameter> dependents(BooleanParameter p, boolean selected) {
        if (!(p instanceof ParameterImpl impl)) return List.of(); //TODO: Internal usage
        return selected ? impl.getEnabledOnSelectionParameters() //TODO: Internal usage
                        : impl.getDisabledOnSelectionParameters(); //TODO: Internal usage
    }

    static boolean defaultSelection(BooleanParameter p) {
        Object value = COConfigurationManager.getDefault(p.getConfigKeyName()); //TODO: Internal usage
        return Boolean.TRUE.equals(value) || value instanceof Number n && n.longValue() != 0;
    }

    static boolean multiline(Parameter p) {
        return p instanceof StringParameterImpl s && s.getMultiLine() > 0; //TODO: Internal usage
    }

    static boolean valid(Parameter p, Object input) {
        if (p instanceof StringParameterImpl s && input instanceof String text) { //TODO: Internal usage
            String chars = s.getValidChars(); //TODO: Internal usage
            if (chars != null) {
                if (!s.isValidCharsCaseSensitive()) { //TODO: Internal usage
                    text = text.toLowerCase(Locale.ROOT);
                    chars = chars.toLowerCase(Locale.ROOT);
                }
                for (int i = 0; i < text.length(); i++) if (chars.indexOf(text.charAt(i)) < 0) return false;
            }
        }
        return !(p instanceof ParameterImpl impl) || impl.validate(input).valid; //TODO: Internal usage
    }

    static boolean hasOverride(Parameter p) {
        if (p instanceof ColorParameterImpl color) return color.isOverridden(); //TODO: Internal usage
        return p.hasBeenSet();
    }

    static boolean canSetFile(Parameter p) {
        return p instanceof FileParameterImpl; //TODO: Internal usage
    }

    static void setFile(FileParameter p, String name) {
        ((FileParameterImpl) p).setFileName(name); //TODO: Internal usage
    }

    static boolean canFire(Parameter p) {
        return p instanceof ActionParameterImpl; //TODO: Internal usage
    }

    static void fire(ActionParameter p) {
        ((ActionParameterImpl) p).fireParameterChanged(); //TODO: Internal usage
    }
}
