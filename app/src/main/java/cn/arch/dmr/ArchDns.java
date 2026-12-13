package cn.arch.dmr;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import okhttp3.Dns;

/** System DNS for the ARCH voice endpoint. The hard-coded fallback IP is disabled. */
final class ArchDns implements Dns {
    private static final ArchDns INSTANCE = new ArchDns();

    static ArchDns get() { return INSTANCE; }

    private ArchDns() {}

    @Override public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        return Dns.SYSTEM.lookup(hostname);
    }
}