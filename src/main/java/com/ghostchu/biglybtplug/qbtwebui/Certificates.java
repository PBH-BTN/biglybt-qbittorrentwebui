package com.ghostchu.biglybtplug.qbtwebui;

import com.google.gson.JsonObject;
import javax.net.ssl.*;
import java.io.InputStream;
import java.nio.file.*;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

final class Certificates {
    private Certificates() {}

    static SSLContext load(JsonObject settings) {
        try {
            String pem = Files.readString(Path.of(settings.get("web_ui_https_key_path").getAsString()));
            if (!pem.contains("-----BEGIN PRIVATE KEY-----"))
                throw new ApiError(400,"Expected an unencrypted PKCS#8 PEM key");
            Certificate[] chain;
            try (InputStream in = Files.newInputStream(Path.of(settings.get("web_ui_https_cert_path").getAsString()))) {
                chain = CertificateFactory.getInstance("X.509").generateCertificates(in).toArray(Certificate[]::new);
            }
            byte[] der = Base64.getMimeDecoder().decode(pem.split("-----BEGIN PRIVATE KEY-----")[1].split("-----END PRIVATE KEY-----")[0]);
            String algorithm = chain[0].getPublicKey().getAlgorithm();
            var key = KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(der));
            Signature check = Signature.getInstance(algorithm.equals("EC") ? "SHA256withECDSA" : "SHA256withRSA");
            check.initSign(key);
            byte[] signed = check.sign();
            check.initVerify(chain[0].getPublicKey());
            if (!check.verify(signed)) throw new ApiError(400,"Certificate does not match the key");
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null);
            store.setKeyEntry("web",key,new char[0],chain);
            var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(store,new char[0]);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(managers.getKeyManagers(),null,null);
            return ctx;
        } catch (ApiError e) { throw e; }
        catch (Exception e) { throw new ApiError(400,"Cannot load the HTTPS certificate and key"); }
    }
}
