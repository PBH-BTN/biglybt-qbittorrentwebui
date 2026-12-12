package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginInterface;
import com.biglybt.pif.utils.LocaleUtilities;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Keep the desktop locale intact when the WebUI uses a different language. */
final class HostText {
    private static final Pattern REF = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_.-]*)}");
    private static final ResourceBundle.Control PROPERTIES =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);
    private final LocaleUtilities host;
    private final Locale locale;
    private final ResourceBundle bundle;
    private final String appName;

    HostText(Context c) {
        host = c.pi.getUtilities().getLocaleUtilities();
        appName = c.pi.getApplicationName();
        String lang = c.settings.string("locale").split("@",2)[0].replace('_','-');
        locale = Locale.forLanguageTag(lang);
        ResourceBundle found = null;
        if (!locale.equals(host.getCurrentLocale())) {
            try {
                found = ResourceBundle.getBundle("com.biglybt.internat.MessagesBundle",locale, //TODO: Internal usage
                        PluginInterface.class.getClassLoader(),PROPERTIES);
            } catch (MissingResourceException ignored) {
                // Some host packages expose only the PIF's active message bundle.
            }
        }
        bundle = found;
    }

    boolean chinese() { return locale.getLanguage().equals("zh"); }

    String localise(String key) { return resolve(key,0); }

    private String resolve(String key,int depth) {
        if (key == null || key.isBlank()) return null;
        if (key.length() >= 2 && key.startsWith("!") && key.endsWith("!"))
            return key.substring(1,key.length()-1);
        if (bundle == null || !bundle.containsKey(key)) return host.localise(key);
        String text = bundle.getString(key);
        if (depth >= 4 || !text.contains("{")) return text;
        return REF.matcher(text).replaceAll(match -> {
            String sub = match.group(1);
            String value = "base.product.name".equals(sub) ? appName : resolve(sub,depth+1);
            return Matcher.quoteReplacement(value == null ? match.group() : value);
        });
    }
}
