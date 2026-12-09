package com.dsh.peers;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Collections;
import java.util.List;

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.session.SessionContext;
import org.apache.sshd.common.util.OsUtils;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.password.PasswordAuthenticator;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.command.CommandFactory;
import org.apache.sshd.server.session.ServerSession;
import org.apache.sshd.server.shell.InvertedShellWrapper;
import org.apache.sshd.server.shell.ProcessShell;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

/** 进程内 sshd：只开 exec 与 sftp，不开 pty；口令与桌面插件同源（网络密钥派生）。 */
public class SshRunner {

    public interface Log { void line(String text); }
    /** 口令校验：认就回档位（`workspace` / `full`），不认回 null。 */
    public interface Auth { String accessFor(String user, String password); }

    public static final String USER = "dsh";

    private SshServer server;
    private final Log log;
    private final File dir;

    public SshRunner(File dir, Log log) {
        this.dir = dir;
        this.log = log;
    }

    public void start(int port, final Auth auth, String rootPath) throws Exception {
        String abs = dir.getAbsolutePath();
        System.setProperty("user.home", abs);
        System.setProperty("user.dir", abs);
        OsUtils.setAndroid(Boolean.TRUE);

        final KeyPair hostKey = loadOrCreateHostKey();

        Path root = Paths.get(rootPath);
        File rootDir = root.toFile();
        if (!rootDir.exists()) throw new IOException("SFTP 根不存在: " + rootPath);

        SshServer sshd = SshServer.setUpDefaultServer();
        sshd.setHost("0.0.0.0");
        sshd.setPort(port);
        sshd.setKeyPairProvider(new KeyPairProvider() {
            @Override
            public List<KeyPair> loadKeys(SessionContext session) {
                return Collections.singletonList(hostKey);
            }
        });
        sshd.setPasswordAuthenticator(new PasswordAuthenticator() {
            @Override
            public boolean authenticate(String user, String password, ServerSession session) {
                String access = USER.equals(user) ? auth.accessFor(user, password) : null;
                log.line("auth " + user + " -> " + (access == null ? "拒绝" : access));
                return access != null;
            }
        });
        sshd.setCommandFactory(new CommandFactory() {
            @Override
            public Command createCommand(ChannelSession channel, String command) {
                log.line("exec: " + command);
                return new InvertedShellWrapper(new ProcessShell("/system/bin/sh", "-c", command));
            }
        });
        sshd.setSubsystemFactories(Collections.singletonList(new SftpSubsystemFactory.Builder().build()));
        sshd.setFileSystemFactory(new VirtualFileSystemFactory(root));

        sshd.start();
        this.server = sshd;
        log.line("ssh 就绪 port=" + port + " hostkey=" + fingerprint(hostKey.getPublic()));
    }

    public void stop() {
        SshServer s = server;
        server = null;
        if (s != null) {
            try { s.stop(true); } catch (Exception ignored) { }
        }
    }

    KeyPair loadOrCreateHostKey() throws Exception {
        File priv = new File(dir, "hostkey.p8");
        File pub = new File(dir, "hostkey.x509");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.exists() && pub.exists()) {
            return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(readFile(pub))),
                    kf.generatePrivate(new PKCS8EncodedKeySpec(readFile(priv))));
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        writeFile(priv, kp.getPrivate().getEncoded());
        writeFile(pub, kp.getPublic().getEncoded());
        return kp;
    }

    /** 与桌面端 known_hosts 固定用的那条指纹同形（SHA256 + 十六进制）。 */
    public static String fingerprint(PublicKey key) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(key.getEncoded());
            StringBuilder sb = new StringBuilder("SHA256:");
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    static byte[] readFile(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    static void writeFile(File f, byte[] data) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }
}
