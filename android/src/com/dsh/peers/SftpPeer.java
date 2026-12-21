package com.dsh.peers;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.future.ConnectFuture;
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClientFactory;
import org.json.JSONObject;

import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * SFTP 访问端：手机作为客户端直连目标节点的 SSH/SFTP 子系统。
 * 与桌面插件访问面同口径：用户 `dsh`，口令为网络密钥派生的那把（{@link ConnectionCode#token}），
 * 同一条 SSH 连接上开 SFTP 通道。服务端主机密钥直接放行，与桌面 hostVerifier 一致。
 *
 * 只做只读：列目录、取属性、读字节流；改名/删除/上传不在 P1 范围。
 */
public class SftpPeer {

    private static final int CONNECT_TIMEOUT_MS = 20_000;

    private SshClient client;
    private ClientSession session;
    private SftpClient sftp;
    private boolean closed;

    /** 建立 SSH 会话并懒开 SFTP 通道。host/port 为本机转发口（127.0.0.1:22224）。 */
    public void connect(String host, int port, String password) throws Exception {
        close();
        SshClient ssh = SshClient.setUpDefaultClient();
        ssh.setServerKeyVerifier(AcceptAllServerKeyVerifier.INSTANCE);
        ssh.addPasswordIdentity(password);
        ssh.start();
        try {
            ConnectFuture future = ssh.connect(SshRunner.USER, host, port);
            future.verify(CONNECT_TIMEOUT_MS);
            ClientSession sess = future.getClientSession();
            if (sess == null) throw new Exception("对端没有完成 SSH 握手");
            // connect 只完成密钥交换，认证要显式等待；否则 SFTP 通道会在认证完成前发出，
            // 服务端按未认证状态拒绝 channel open，子系统挂起超时。
            sess.auth().verify(CONNECT_TIMEOUT_MS);
            if (!sess.isAuthenticated()) throw new Exception("对端拒绝了 SSH 口令");
            SftpClient fs = SftpClientFactory.instance().createSftpClient(sess);
            this.client = ssh;
            this.session = sess;
            this.sftp = fs;
            this.closed = false;
        } catch (Exception e) {
            ssh.stop();
            throw new Exception("SSH[" + e.getClass().getSimpleName() + "] " + e.getMessage(), e);
        }
    }

    /** 列目录：条目结构仿桌面 sftpEntryOf：`{name,path,directory,size,mtime}`。 */
    public List<JSONObject> list(String path) throws Exception {
        Iterable<SftpClient.DirEntry> entries = sftp.readDir(path);
        List<JSONObject> out = new ArrayList<JSONObject>();
        for (SftpClient.DirEntry entry : entries) {
            String name = entry.getFilename();
            if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name)) continue;
            SftpClient.Attributes attrs = entry.getAttributes();
            JSONObject item = new JSONObject();
            item.put("name", name);
            item.put("path", join(path, name));
            item.put("directory", attrs != null && attrs.isDirectory());
            item.put("size", attrs != null ? attrs.getSize() : 0);
            item.put("mtime", modifyMillis(attrs));
            out.add(item);
        }
        Collections.sort(out, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                boolean da = a.optBoolean("directory");
                boolean db = b.optBoolean("directory");
                if (da != db) return da ? -1 : 1;
                return a.optString("name").compareToIgnoreCase(b.optString("name"));
            }
        });
        return out;
    }

    /** 取单条属性：`{path,directory,size,mtime}`。 */
    public JSONObject stat(String path) throws Exception {
        SftpClient.Attributes attrs = sftp.lstat(path);
        JSONObject item = new JSONObject();
        item.put("path", path);
        item.put("directory", attrs != null && attrs.isDirectory());
        item.put("size", attrs != null ? attrs.getSize() : 0);
        item.put("mtime", modifyMillis(attrs));
        return item;
    }

    /** 读文件字节流：调用方读完负责关闭。目录由调用方先判掉。 */
    public InputStream openRead(String path) throws Exception {
        return sftp.read(path);
    }

    /** 打开可按字节偏移定位的文件通道：供 Range 区间读取，调用方负责关闭。 */
    public FileChannel openChannel(String path) throws Exception {
        return sftp.openRemoteFileChannel(path, SftpClient.OpenMode.Read);
    }

    public boolean isConnected() {
        return !closed && sftp != null && session != null && session.isOpen();
    }

    public void close() {
        closed = true;
        if (sftp != null) {
            try { sftp.close(); } catch (Exception ignored) { }
            sftp = null;
        }
        if (session != null) {
            try { session.close(); } catch (Exception ignored) { }
            session = null;
        }
        if (client != null) {
            try { client.stop(); } catch (Exception ignored) { }
            client = null;
        }
    }

    private static long modifyMillis(SftpClient.Attributes attrs) {
        if (attrs == null || attrs.getModifyTime() == null) return 0;
        try { return attrs.getModifyTime().toMillis(); } catch (Exception ignored) { return 0; }
    }

    /** 虚拟路径拼接：根 `/` 不产生双分隔符。 */
    static String join(String dir, String name) {
        if (dir == null || dir.isEmpty() || "/".equals(dir)) return "/" + name;
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }
}
