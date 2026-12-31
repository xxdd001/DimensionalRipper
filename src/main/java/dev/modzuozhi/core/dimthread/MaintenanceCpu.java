package dev.modzuozhi.core.dimthread;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/** Sampling only. Never enable a JVM-wide monitoring option on behalf of a server. */
final class MaintenanceCpu {
    private static final ThreadMXBean BEAN=lookup();
    private static ThreadMXBean lookup(){
        try {
            ThreadMXBean b=ManagementFactory.getThreadMXBean();
            return b.isCurrentThreadCpuTimeSupported() && b.isThreadCpuTimeEnabled()?b:null;
        }catch(RuntimeException | LinkageError unavailable){return null;}
    }
    static long time(){return BEAN==null?-1:BEAN.getCurrentThreadCpuTime();}
}
