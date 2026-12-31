package dev.modzuozhi.core.dimthread;
import dev.modzuozhi.ModZuozhi;
public class StallTest {
    public static void main(String[] args)throws Exception {
        StallProbe.beat();
        for(int i=0;i<100 && ModZuozhi.LOGGER.warnings==0;i++)Thread.sleep(100);
        assert ModZuozhi.LOGGER.warnings==1;
        Thread.sleep(2200);
        assert ModZuozhi.LOGGER.warnings==1;
        StallProbe.stop();
        System.out.println("PASS stall probe captured once across consecutive checks");
    }
}
