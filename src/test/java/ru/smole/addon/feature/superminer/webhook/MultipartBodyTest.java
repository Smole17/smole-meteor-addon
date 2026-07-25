package ru.smole.addon.feature.superminer.webhook;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RFC 7578 framing. Discord answers a malformed body with a 400 and no explanation,
 * so the byte-exact assertion is the only thing standing between a subtle CRLF slip
 * and an alert that silently never arrives.
 */
class MultipartBodyTest {

    private static String asString(byte[] body) {
        return new String(body, StandardCharsets.UTF_8);
    }

    @Test
    void a_json_only_body_has_one_part_and_a_closing_delimiter() {
        byte[] body = MultipartBody.build("BOUND", "{\"a\":1}", List.of());
        assertEquals(
            "--BOUND\r\n"
                + "Content-Disposition: form-data; name=\"payload_json\"\r\n"
                + "Content-Type: application/json\r\n"
                + "\r\n"
                + "{\"a\":1}\r\n"
                + "--BOUND--\r\n",
            asString(body));
    }

    @Test
    void a_file_part_carries_its_filename_and_content_type() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
        byte[] body = MultipartBody.build("BOUND", "{}",
            List.of(new MultipartBody.Part("files[0]", "game.jpg", "image/jpeg", jpeg)));
        String s = asString(body);
        assertTrue(s.contains("Content-Disposition: form-data; name=\"files[0]\"; "
            + "filename=\"game.jpg\"\r\n"), s);
        assertTrue(s.contains("Content-Type: image/jpeg\r\n\r\n"), s);
        assertTrue(s.endsWith("\r\n--BOUND--\r\n"), s);
    }

    @Test
    void binary_payload_bytes_survive_unchanged() {
        // A UTF-8 round trip would corrupt these; the builder must work on bytes.
        byte[] raw = new byte[256];
        for (int i = 0; i < 256; i++) raw[i] = (byte) i;
        byte[] body = MultipartBody.build("B", "{}",
            List.of(new MultipartBody.Part("files[0]", "f.bin", "application/octet-stream", raw)));

        byte[] marker = "\r\n\r\n".getBytes(StandardCharsets.UTF_8);
        int start = indexOfLast(body, marker) + marker.length;
        byte[] extracted = new byte[256];
        System.arraycopy(body, start, extracted, 0, 256);
        assertArrayEquals(raw, extracted);
    }

    @Test
    void several_files_appear_in_the_order_given() {
        byte[] body = MultipartBody.build("B", "{}", List.of(
            new MultipartBody.Part("files[0]", "game.jpg", "image/jpeg", new byte[]{1}),
            new MultipartBody.Part("files[1]", "inventory.jpg", "image/jpeg", new byte[]{2})));
        String s = asString(body);
        assertTrue(s.indexOf("game.jpg") < s.indexOf("inventory.jpg"), s);
        assertEquals(4, countOccurrences(s, "--B\r\n") + countOccurrences(s, "--B--\r\n"));
    }

    @Test
    void the_content_type_header_carries_the_boundary() {
        assertEquals("multipart/form-data; boundary=XYZ", MultipartBody.contentType("XYZ"));
    }

    @Test
    void payload_json_is_present_even_when_files_are_attached() {
        String jsonContent = "{\"title\":\"Alert\",\"description\":\"Test\"}";
        byte[] body = MultipartBody.build("B", jsonContent, List.of(
            new MultipartBody.Part("files[0]", "game.jpg", "image/jpeg", new byte[]{1})));
        String s = asString(body);
        assertTrue(s.contains("Content-Disposition: form-data; name=\"payload_json\""), s);
        assertTrue(s.contains("Content-Type: application/json"), s);
        assertTrue(s.contains(jsonContent), s);
    }

    private static int indexOfLast(byte[] haystack, byte[] needle) {
        for (int i = haystack.length - needle.length; i >= 0; i--) {
            boolean hit = true;
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) { hit = false; break; }
            }
            if (hit) return i;
        }
        return -1;
    }

    private static int countOccurrences(String s, String sub) {
        int n = 0, i = 0;
        while ((i = s.indexOf(sub, i)) >= 0) { n++; i += sub.length(); }
        return n;
    }
}
