package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FrameLinkTest {

    private static byte[] frame(int id, byte[] payload) {
        return FrameCodec.encode(new PacketData(id, payload), FrameCodec.NO_COMPRESSION);
    }

    @Test
    void frames_written_on_one_end_arrive_on_the_other() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket clientSocket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
            Socket serverSocket = listener.accept();

            BlockingQueue<byte[]> received = new LinkedBlockingQueue<>();
            FrameLink serverSide = FrameLink.start(serverSocket, serverSocket.getInputStream(),
                "test-server", received::add, () -> { });
            FrameLink clientSide = FrameLink.start(clientSocket, clientSocket.getInputStream(),
                "test-client", body -> { }, () -> { });

            clientSide.send(frame(7, new byte[] {1, 2, 3}));

            byte[] body = received.poll(5, TimeUnit.SECONDS);
            assertNotNull(body, "the frame did not arrive");
            assertEquals(7, FrameCodec.decode(body, FrameCodec.NO_COMPRESSION).id());

            clientSide.close();
            serverSide.close();
        }
    }

    @Test
    void a_peer_hanging_up_reports_the_link_as_closed() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket clientSocket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
            Socket serverSocket = listener.accept();

            CountDownLatch gone = new CountDownLatch(1);
            FrameLink serverSide = FrameLink.start(serverSocket, serverSocket.getInputStream(),
                "test-server", body -> { }, gone::countDown);

            clientSocket.close();

            assertTrue(gone.await(5, TimeUnit.SECONDS), "the reader never reported the hang-up");
            serverSide.close();
        }
    }

    @Test
    void closing_a_link_reports_it_once() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket clientSocket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
            Socket serverSocket = listener.accept();

            AtomicInteger closedCount = new AtomicInteger();
            CountDownLatch firstClose = new CountDownLatch(1);
            FrameLink link = FrameLink.start(serverSocket, serverSocket.getInputStream(),
                "test-server", body -> { }, () -> {
                    closedCount.incrementAndGet();
                    firstClose.countDown();
                });

            link.close();
            assertTrue(firstClose.await(5, TimeUnit.SECONDS), "onClosed never fired");
            link.close();

            // Give reader thread time to finish if it hasn't already
            Thread.sleep(100);
            assertEquals(1, closedCount.get(), "onClosed should fire exactly once");
            clientSocket.close();
        }
    }

    @Test
    void sending_after_close_is_ignored() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket clientSocket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
            Socket serverSocket = listener.accept();

            FrameLink link = FrameLink.start(serverSocket, serverSocket.getInputStream(),
                "test-server", body -> { }, () -> { });
            link.close();
            link.send(frame(1, new byte[0]));

            // Verify the frame was not delivered by attempting to read from the peer with timeout
            clientSocket.setSoTimeout(500);
            InputStream in = clientSocket.getInputStream();
            SocketTimeoutException timeoutOrEOF = assertThrows(SocketTimeoutException.class,
                () -> { int b = in.read(); if (b < 0) throw new SocketTimeoutException("EOF"); },
                "the post-close send() was not ignored — a frame arrived");
        }
    }
}
