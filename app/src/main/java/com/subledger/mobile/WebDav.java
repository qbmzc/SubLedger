package com.subledger.mobile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * The few WebDAV requests {@link SyncEngine} needs, inside one folder of the user's server: HTTPS
 * with Basic authentication only. Uses only {@code java.*}. Blocking; call off the main thread.
 */
final class WebDav {
    private static final int MAX_REDIRECTS = 3;

    /** A downloaded file. */
    static final class Content {
        final byte[] bytes;
        /** Usable for {@code If-Match}, or null. */
        final String etag;

        Content(byte[] bytes, String etag) {
            this.bytes = bytes;
            this.etag = etag;
        }
    }

    private final URL root;
    /** Encoded path segments of the folder below {@link #root}. */
    private final String[] folder;
    private final String authorization;

    /** Throws {@link IllegalArgumentException} with a message for the user when the address is unusable. */
    WebDav(String address, String folder, String user, String password) {
        String base = address.trim();
        if (!base.endsWith("/")) {
            base += "/";
        }
        try {
            URI uri = new URI(base.replace(" ", "%20"));
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
                throw new IllegalArgumentException("地址需要以 https:// 开头，且不含账号和参数");
            }
            root = new URL(uri.toASCIIString());
        } catch (URISyntaxException | IOException ex) {
            throw new IllegalArgumentException("地址格式不正确");
        }
        String path = folder.trim().replaceAll("^/+|/+$", "");
        this.folder = path.split("/+");
        for (int i = 0; i < this.folder.length; i++) {
            String segment = this.folder[i].trim();
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("文件夹名称无效");
            }
            this.folder[i] = encode(segment);
        }
        authorization = "Basic " + Base64.getEncoder().encodeToString(
                (user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String segment) {
        StringBuilder text = new StringBuilder();
        for (byte value : segment.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (value & 0xFF);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || "-_.~".indexOf(c) >= 0) {
                text.append(c);
            } else {
                text.append('%').append(Character.forDigit(c >> 4, 16)).append(Character.forDigit(c & 15, 16));
            }
        }
        return text.toString();
    }

    private URL url(String path) throws IOException {
        return new URL(root, root.getPath() + String.join("/", folder) + "/" + path);
    }

    /** Downloads a small file into memory, or null when it does not exist. */
    Content get(String path, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String[] etag = new String[1];
        return download(path, out, limit, etag) ? new Content(out.toByteArray(), etag[0]) : null;
    }

    /** Downloads into {@code target}, complete or not at all. False when the file does not exist. */
    boolean get(String path, File target, long limit) throws IOException {
        File part = new File(target.getPath() + ".part");
        try {
            boolean found;
            try (OutputStream out = new FileOutputStream(part)) {
                found = download(path, out, limit, new String[1]);
            }
            if (found && !part.renameTo(target)) {
                throw new IOException("无法保存下载的附件，请检查可用空间");
            }
            return found;
        } finally {
            part.delete();
        }
    }

    private boolean download(String path, OutputStream out, long limit, String[] etag) throws IOException {
        URL url = url(path);
        for (int hop = 0; ; hop++) {
            HttpURLConnection connection = open(url, "GET");
            try {
                int status = connection.getResponseCode();
                if (status == 404 || status == 409 || status == 410) {
                    // 409: some servers say so when the folder itself is missing.
                    return false;
                }
                String location = connection.getHeaderField("Location");
                if (status >= 300 && status < 400 && location != null && hop < MAX_REDIRECTS) {
                    // Some servers hand downloads to a storage host.
                    url = new URL(url, location);
                    if (!"https".equalsIgnoreCase(url.getProtocol())) {
                        throw new IOException("服务器跳转到了不加密的地址，已停止");
                    }
                    continue;
                }
                if (status != 200) {
                    throw failure(status);
                }
                String tag = connection.getHeaderField("ETag");
                etag[0] = tag != null && tag.startsWith("\"") ? tag : null;
                long expected = connection.getContentLengthLong();
                long total = 0;
                byte[] buffer = new byte[64 * 1024];
                try (InputStream in = connection.getInputStream()) {
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        total += count;
                        if (total > limit) {
                            throw new IOException("云端文件过大");
                        }
                        out.write(buffer, 0, count);
                    }
                }
                if (expected >= 0 && total != expected) {
                    throw new IOException("下载中断，请稍后再试");
                }
                return true;
            } finally {
                connection.disconnect();
            }
        }
    }

    /**
     * Uploads {@code bytes}. With {@code guarded}, only while the server still has version
     * {@code etag} (null: only when there is none yet); returns false when it refuses because of that.
     */
    boolean put(String path, byte[] bytes, boolean guarded, boolean exists, String etag) throws IOException {
        HttpURLConnection connection = open(url(path), "PUT");
        try {
            if (guarded && !exists) {
                connection.setRequestProperty("If-None-Match", "*");
            } else if (guarded && etag != null) {
                connection.setRequestProperty("If-Match", etag);
            }
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int status = connection.getResponseCode();
            if (status == 412) {
                return false;
            }
            requireSuccess(status);
            return true;
        } finally {
            connection.disconnect();
        }
    }

    void put(String path, File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            HttpURLConnection connection = open(url(path), "PUT");
            try {
                connection.setRequestProperty("Content-Type", "application/octet-stream");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(file.length());
                byte[] buffer = new byte[64 * 1024];
                try (OutputStream out = connection.getOutputStream()) {
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        out.write(buffer, 0, count);
                    }
                }
                requireSuccess(connection.getResponseCode());
            } finally {
                connection.disconnect();
            }
        }
    }

    void delete(String path) throws IOException {
        HttpURLConnection connection = open(url(path), "DELETE");
        try {
            int status = connection.getResponseCode();
            if (status != 404) {
                requireSuccess(status);
            }
        } finally {
            connection.disconnect();
        }
    }

    /** Creates the sync folder, level by level, and {@code child} inside it, where missing. */
    void makeFolders(String child) throws IOException {
        StringBuilder path = new StringBuilder(root.getPath());
        for (String segment : folder) {
            makeFolder(path.append(segment).append('/').toString());
        }
        makeFolder(path.append(child).append('/').toString());
    }

    /**
     * MKCOL over a plain TLS socket: {@link HttpURLConnection} refuses methods outside HTTP/1.1.
     * The certificate and host name are checked as usual.
     */
    private void makeFolder(String path) throws IOException {
        int port = root.getPort() < 0 ? 443 : root.getPort();
        try (java.net.Socket plain = new java.net.Socket()) {
            plain.connect(new java.net.InetSocketAddress(root.getHost(), port), 15_000);
            plain.setSoTimeout(30_000);
            // Layered on the connected socket with the host name, so the server gets it (SNI).
            try (SSLSocket socket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(plain, root.getHost(), port, true)) {
                SSLParameters parameters = socket.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                socket.setSSLParameters(parameters);
                String host = root.getHost() + (root.getPort() < 0 ? "" : ":" + root.getPort());
                OutputStream out = socket.getOutputStream();
                out.write(("MKCOL " + path + " HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: " + authorization
                        + "\r\nUser-Agent: SubLedger-Android\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                StringBuilder line = new StringBuilder();
                InputStream in = socket.getInputStream();
                int c;
                while ((c = in.read()) != -1 && c != '\n' && line.length() < 200) {
                    line.append((char) c);
                }
                String[] parts = line.toString().trim().split(" ");
                if (parts.length < 2 || !parts[1].matches("\\d{3}")) {
                    throw new IOException("服务器没有按 WebDAV 应答，请检查地址");
                }
                int status = Integer.parseInt(parts[1]);
                // 405: it exists already.
                if (status != 405) {
                    requireSuccess(status);
                }
            }
        }
    }

    private HttpURLConnection open(URL url, String method) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(60_000);
        connection.setRequestMethod(method);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("User-Agent", "SubLedger-Android");
        // Compressed transfers get altered ETags on some servers.
        connection.setRequestProperty("Accept-Encoding", "identity");
        // Never hand the password to a host the user did not enter.
        if (url.getHost().equalsIgnoreCase(root.getHost()) && url.getPort() == root.getPort()) {
            connection.setRequestProperty("Authorization", authorization);
        }
        return connection;
    }

    private static void requireSuccess(int status) throws IOException {
        if (status < 200 || status >= 300) {
            throw failure(status);
        }
    }

    private static IOException failure(int status) {
        String reason;
        if (status == 401) {
            reason = "账号或密码不对（坚果云等需要用「应用密码」，不是登录密码）";
        } else if (status == 403) {
            reason = "没有权限，请检查密码和文件夹";
        } else if (status == 404 || status == 409) {
            reason = "云端文件夹不存在，请检查地址";
        } else if (status == 405 || status == 501) {
            reason = "这个地址不支持 WebDAV，请检查地址";
        } else if (status == 413 || status == 507) {
            reason = "云端空间不足或文件过大";
        } else if (status == 429 || status == 503) {
            reason = "服务器繁忙或请求太频繁，请稍后再试";
        } else if (status >= 300 && status < 400) {
            reason = "地址被跳转，请填写最终的 WebDAV 地址";
        } else {
            reason = "服务器返回错误 " + status;
        }
        return new IOException(reason);
    }
}
