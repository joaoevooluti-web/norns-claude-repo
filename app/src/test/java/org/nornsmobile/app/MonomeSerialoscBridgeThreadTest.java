package org.nornsmobile.app;

import org.junit.Test;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/**
 * No S10 o log mostrava "serialosc discovery: null". O LuaHost chama start() no onCreate (thread de
 * UI) e o Android lanca NetworkOnMainThreadException, sem mensagem, em qualquer envio UDP ali; por
 * isso o primeiro anuncio (/serialosc/list e /serialosc/notify) nunca saia. Aqui o socket de teste
 * registra em qual thread cada envio acontece, sem mandar nada para a rede da maquina de teste.
 */
public class MonomeSerialoscBridgeThreadTest {
    private static final MonomeSerialoscBridge.Listener NO_LISTENER = new MonomeSerialoscBridge.Listener() {
        @Override public void onDeviceAdded(MonomeSerialoscBridge.Device device) { }
        @Override public void onDeviceRemoved(MonomeSerialoscBridge.Device device) { }
        @Override public void onDeviceInfo(MonomeSerialoscBridge.Device device) { }
        @Override public void onGridKey(int deviceId, int x, int y, int state) { }
        @Override public void onGridTilt(int deviceId, int x, int y, int z) { }
        @Override public void onArcDelta(int deviceId, int ring, int delta) { }
        @Override public void onArcKey(int deviceId, int ring, int state) { }
    };

    /** Como NetworkOnMainThreadException: e uma RuntimeException cujo getMessage() e null. */
    private static final class NoMessage extends RuntimeException {
        NoMessage() { super(); }
    }

    /** Guarda cada pacote enviado e a thread que o enviou; opcionalmente falha como o Android. */
    private static final class RecordingSocket extends DatagramSocket {
        final List<DatagramPacket> sent = Collections.synchronizedList(new ArrayList<DatagramPacket>());
        final Set<Thread> senders = ConcurrentHashMap.newKeySet();
        final CountDownLatch firstPair = new CountDownLatch(2);
        final boolean failLikeAndroid;

        RecordingSocket(boolean failLikeAndroid) throws IOException {
            super(0);
            this.failLikeAndroid = failLikeAndroid;
        }

        @Override public void send(DatagramPacket packet) throws IOException {
            senders.add(Thread.currentThread());
            sent.add(packet);
            firstPair.countDown();
            if (failLikeAndroid) throw new NoMessage();
        }
    }

    @Test public void firstDiscoveryGoesOutOnTheReceiverThreadNeverOnTheCallerThread() throws Exception {
        RecordingSocket socket = new RecordingSocket(false);
        MonomeSerialoscBridge bridge = new MonomeSerialoscBridge(NO_LISTENER, () -> socket);
        try {
            assertTrue(bridge.start());
            assertTrue("a primeira descoberta nao saiu", socket.firstPair.await(5, TimeUnit.SECONDS));
            assertFalse("envio UDP na thread que chamou start(): no Android e NetworkOnMainThreadException",
                    socket.senders.contains(Thread.currentThread()));
            for (Thread sender : socket.senders) assertEquals("norns-serialosc", sender.getName());
        } finally {
            bridge.close();
        }
    }

    @Test public void firstDiscoveryAnnouncesListThenNotifyWithTheReplyAddressToPort12002() throws Exception {
        RecordingSocket socket = new RecordingSocket(false);
        MonomeSerialoscBridge bridge = new MonomeSerialoscBridge(NO_LISTENER, () -> socket);
        try {
            assertTrue(bridge.start());
            assertTrue(socket.firstPair.await(5, TimeUnit.SECONDS));
            DatagramPacket list = socket.sent.get(0);
            DatagramPacket notify = socket.sent.get(1);
            assertEquals(12002, list.getPort());
            assertEquals(12002, notify.getPort());
            assertEquals(list.getAddress(), notify.getAddress());
            Object[] listMessage = OscBridge.decode(list.getData(), list.getLength());
            Object[] notifyMessage = OscBridge.decode(notify.getData(), notify.getLength());
            assertEquals("/serialosc/list", listMessage[0]);
            assertEquals("/serialosc/notify", notifyMessage[0]);
            for (Object[] message : new Object[][]{listMessage, notifyMessage}) {
                Object[] args = (Object[]) message[1];
                assertEquals(2, args.length);
                assertTrue("endereco de resposta", args[0] instanceof String && !((String) args[0]).isEmpty());
                assertEquals("porta de resposta e a do socket de escuta",
                        socket.getLocalPort(), ((Number) args[1]).intValue());
            }
        } finally {
            bridge.close();
        }
    }

    @Test public void manualRefreshStillSendsFromTheCallingLuaThread() throws Exception {
        RecordingSocket socket = new RecordingSocket(false);
        MonomeSerialoscBridge bridge = new MonomeSerialoscBridge(NO_LISTENER, () -> socket);
        try {
            assertTrue(bridge.start());
            assertTrue(socket.firstPair.await(5, TimeUnit.SECONDS));
            int before = socket.sent.size();
            assertTrue(bridge.refresh());
            assertTrue("refresh() manual nao enviou", socket.sent.size() >= before + 2);
            assertTrue(socket.senders.contains(Thread.currentThread()));
        } finally {
            bridge.close();
        }
    }

    @Test public void aDiscoveryFailureWithoutMessageIsLoggedByItsClassNameAndStartStillSucceeds() throws Exception {
        AppLog.clear();
        RecordingSocket socket = new RecordingSocket(true);
        MonomeSerialoscBridge bridge = new MonomeSerialoscBridge(NO_LISTENER, () -> socket);
        try {
            assertTrue("falha na descoberta nao pode impedir o start()", bridge.start());
            // com a falha, o primeiro send() aborta o laco: so um pacote chega, entao espera o log
            String entry = waitForLog("serialosc discovery:");
            assertNotNull("a falha da descoberta nao foi registrada", entry);
            assertEquals("serialosc discovery: NoMessage", entry);
        } finally {
            bridge.close();
        }
    }

    @Test public void closeStopsAnyFurtherDiscoveryPackets() throws Exception {
        RecordingSocket socket = new RecordingSocket(false);
        MonomeSerialoscBridge bridge = new MonomeSerialoscBridge(NO_LISTENER, () -> socket);
        assertTrue(bridge.start());
        bridge.close();
        int afterClose = socket.sent.size();
        assertFalse(bridge.refresh());
        Thread.sleep(50);
        assertEquals("o receptor atrasado enviou depois do close()", afterClose, socket.sent.size());
        assertTrue(socket.isClosed());
    }

    private static String waitForLog(String prefix) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (AppLog.Entry entry : AppLog.snapshot()) {
                if (entry.text.startsWith(prefix)) return entry.text;
            }
            Thread.sleep(10);
        }
        return null;
    }
}
