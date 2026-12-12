package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.menus.MenuItem;
import java.util.*;

/** Only fields in 'view' are public. Never serialize listeners, targets or PIF metadata. */
final class HostMenuItem {
    @FunctionalInterface
    interface Action {
        void run(String value) throws Exception;
    }

    final String key;
    final Map<String, Object> view = new LinkedHashMap<>();
    final List<HostMenuItem> children = new ArrayList<>();
    final Action action;
    MenuItem owner;

    HostMenuItem(String key, String label, Action action) {
        this.key = key;
        this.action = action;
        view.put("label", label);
        view.put("type", "action");
        view.put("enabled", true);
    }

    HostMenuItem type(String type) {
        view.put("type", type);
        return this;
    }

    HostMenuItem check(boolean checked) {
        view.put("checked", checked);
        return type("check");
    }

    HostMenuItem confirm(String text) {
        view.put("confirm", text);
        return this;
    }

    HostMenuItem disable(String reason) {
        view.put("enabled", false);
        view.put("reason", reason);
        return this;
    }

    HostMenuItem when(boolean available, String reason) {
        return available ? this : disable(reason);
    }

    HostMenuItem input(String label, String value) {
        view.put("input", Map.of("label", label, "value", value, "type", "string"));
        return this;
    }

    HostMenuItem directory(String label, String value) {
        view.put("input", Map.of("label", label, "value", value, "type", "directory"));
        return this;
    }

    HostMenuItem number(String label, String value, int min, int max) {
        view.put("input", Map.of("label", label, "value", value, "type", "int", "min", min, "max", max));
        return this;
    }

    String validated(Request r) {
        if (!(view.get("input") instanceof Map<?, ?> spec)) {
            if (!r.get("value").isEmpty()) throw new ApiError(400, "Unexpected menu input");
            return "";
        }
        String value = r.require("value");
        if (value.length() > 1024 || value.chars().anyMatch(Character::isISOControl))
            throw new ApiError(400, "Invalid menu input");
        if ("int".equals(spec.get("type"))) {
            try {
                int n = Integer.parseInt(value.trim());
                if (n < (int)spec.get("min") || n > (int)spec.get("max")) throw new NumberFormatException();
                return Integer.toString(n);
            } catch (NumberFormatException e) {
                throw new ApiError(400, "Integer outside allowed range");
            }
        }
        return value;
    }

    static HostMenuItem client(String id, String label) {
        HostMenuItem item = new HostMenuItem(id, label, null);
        item.view.put("client", id);
        return item;
    }

    static HostMenuItem group(String key, String label, HostMenuItem... items) {
        HostMenuItem item = new HostMenuItem(key, label, null).type("submenu");
        Collections.addAll(item.children, items);
        return item;
    }

    static HostMenuItem separator() {
        return new HostMenuItem("", "", null).type("separator");
    }
}
