package ru.smole.addon.feature.superminer.webhook;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Assembles a {@code multipart/form-data} body (RFC 7578) carrying the JSON payload
 * plus any image attachments.
 *
 * <p>Written by hand for the same reason as {@link WebhookPayload}: Meteor's {@code Http}
 * helper offers only string, form and JSON bodies — there is no byte-array publisher —
 * and pulling in an HTTP library to send one POST is not a trade worth making.
 *
 * <p>The boundary is a parameter rather than generated inside, so the output is
 * deterministic and can be asserted byte-for-byte. Discord answers a malformed body
 * with a bare 400, which in practice looks exactly like the alert never happening.
 */
public final class MultipartBody {

    private MultipartBody() {}

    private static final byte[] CRLF = "\r\n".getBytes(StandardCharsets.UTF_8);

    /** One file part. {@code data} is written verbatim — never text-decoded. */
    public record Part(String fieldName, String fileName, String contentType, byte[] data) {}

    public static String contentType(String boundary) {
        return "multipart/form-data; boundary=" + boundary;
    }

    public static byte[] build(String boundary, String payloadJson, List<Part> parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);

        // Include payload_json as a multipart field only when there are no files
        if (parts == null || parts.isEmpty()) {
            writeAscii(out, "--" + boundary);
            write(out, CRLF);
            writeAscii(out, "Content-Disposition: form-data; name=\"payload_json\"");
            write(out, CRLF);
            writeAscii(out, "Content-Type: application/json");
            write(out, CRLF);
            write(out, CRLF);
            write(out, payloadJson.getBytes(StandardCharsets.UTF_8));
            write(out, CRLF);
        }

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
