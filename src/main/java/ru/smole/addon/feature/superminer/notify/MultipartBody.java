package ru.smole.addon.feature.superminer.notify;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class MultipartBody {

    private MultipartBody() {}

    private static final byte[] CRLF = "\r\n".getBytes(StandardCharsets.UTF_8);

    public record Part(String fieldName, String fileName, String contentType, byte[] data) {}

    public static String contentType(String boundary) {
        return "multipart/form-data; boundary=" + boundary;
    }

    public static byte[] build(String boundary, String payloadJson, List<Part> parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);

        writeAscii(out, "--" + boundary);
        write(out, CRLF);
        writeAscii(out, "Content-Disposition: form-data; name=\"payload_json\"");
        write(out, CRLF);
        writeAscii(out, "Content-Type: application/json");
        write(out, CRLF);
        write(out, CRLF);
        write(out, payloadJson.getBytes(StandardCharsets.UTF_8));
        write(out, CRLF);

        if (parts != null) {
            for (Part p : parts) {
                writeAscii(out, "--" + boundary);
                write(out, CRLF);
                writeAscii(out, "Content-Disposition: form-data; name=\"" + p.fieldName()
                    + "\"; filename=\"" + p.fileName() + "\"");
                write(out, CRLF);
                writeAscii(out, "Content-Type: " + p.contentType());
                write(out, CRLF);
                write(out, CRLF);
                write(out, p.data());
                write(out, CRLF);
            }
        }

        writeAscii(out, "--" + boundary + "--");
        write(out, CRLF);
        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        write(out, s.getBytes(StandardCharsets.UTF_8));
    }

    private static void write(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }
}
