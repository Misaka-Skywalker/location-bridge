package org.locationbridge.source;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class BridgeRequestReaderTest {
    private static final class Client extends Socket {
        final InputStream in;
        int timeouts;
        Client(String message,int chunk) {
            in=new ByteArrayInputStream(message.getBytes(StandardCharsets.UTF_8)) {
                @Override public int read(byte[] data,int offset,int length) {
                    return super.read(data,offset,Math.min(length,chunk));
                }
            };
        }
        @Override public InputStream getInputStream() { return in; }
        @Override public void setSoTimeout(int millis) {
            if (millis<=0 || millis>2000) throw new AssertionError("unbounded deadline");
            timeouts++;
        }
    }

    private static void check(boolean ok,String label) { if (!ok) throw new AssertionError(label); }
    public static void main(String[] args) throws IOException {
        byte[] buffer=new byte[1024];
        String row="{\"operation\":\"snapshot\",\"nonce\":\"sample\"}";
        Client client=new Client(row+"\n",1024);
        check(row.equals(BridgeRequestReader.read(client,buffer,2000,()->0L)),"complete request");
        check(client.timeouts==1,"one available request should require one read, got "+client.timeouts);
        check("一行".equals(BridgeRequestReader.read(new Client("一行\n",2),buffer,2000,()->1L)),
                "split UTF-8 in a reused buffer");
        check(BridgeRequestReader.read(new Client("abc",2),buffer,2000,()->0L)==null,"no terminator");
        check(BridgeRequestReader.read(new Client("abcd\n",2),new byte[4],2000,()->0L)==null,"too long");
        check("abc".equals(BridgeRequestReader.read(new Client("abc\n",2),new byte[4],2000,()->0L)),
                "terminator at limit");
        long[] clock={0};
        check(BridgeRequestReader.read(new Client("abcdef\n",2),buffer,2000,()->clock[0]+=600)==null,
                "partial reads cannot extend a deadline");
        System.out.println("Bridge request reader tests passed");
    }
}
