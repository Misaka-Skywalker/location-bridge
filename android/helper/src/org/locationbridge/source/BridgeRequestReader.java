package org.locationbridge.source;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.function.LongSupplier;

/** One size-bounded request per client. The deadline covers the entire line. */
final class BridgeRequestReader {
    static String read(Socket client,byte[] bytes,long deadline,LongSupplier now) throws IOException {
        InputStream in=client.getInputStream();
        int size=0;
        while (size<bytes.length) {
            long left=deadline-now.getAsLong();
            if (left<=0) return null;
            client.setSoTimeout((int)left);
            int count=in.read(bytes,size,bytes.length-size);
            if (count<=0 || now.getAsLong()>=deadline) return null;
            int end=size+count;
            while (size<end) {
                if (bytes[size]=='\n') return new String(bytes,0,size,StandardCharsets.UTF_8);
                size++;
            }
        }
        return null;
    }
}
