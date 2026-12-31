package dev.modzuozhi.core.dimthread;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import static java.util.Locale.ROOT;
import dev.modzuozhi.core.dimthread.TickSample.Row;

final class TickChart {
    private static final int[] COLORS = {0x19867e,0x4569da,0xdb8331,0x9056b8,0xb04467,0xc3cdda};
    private static final int INK = 0x152940, MUTED = 0x496079;
    private static void text(Graphics2D g, int x, int y, int size, int color, String value) {
        g.setFont(new Font("SansSerif",size>=23 ? Font.BOLD : Font.PLAIN,size));
        g.setColor(new Color(color));
        g.drawString(value,x,y);
    }
    static void write(List<Row> rows, double seconds, Path folder, String settings) throws IOException {
        boolean cn = new Font("SansSerif",0,18).canDisplay('维');
        double max = Math.max(60,Math.ceil(rows.stream().mapToDouble(Row::ms).max().orElse(0)/10)*10);
        for (int i=0;i<Math.max(1,rows.size());i+=12) {
            int n = Math.min(12,rows.size()-i);
            BufferedImage image = new BufferedImage(1280,265+n*135,BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(Color.WHITE);
                g.fillRect(0,0,1280,image.getHeight());
                text(g,40,56,34,INK,cn?"各维度 Tick 耗时":"Tick cost by dimension");
                text(g,840,52,20,MUTED,String.format(ROOT,"Dimensional Ripper    /    %.1f s    /    %d of %d",seconds,i/12+1,Math.max(1,(rows.size()+11)/12)));
                text(g,40,96,19,MUTED,settings);
                String[] labels = cn ? new String[]{"世界","玩家包","连接","区块发送与刷新","区块维护","其他"}
                        : new String[]{"World","Packets","Connections","Send & flush","Maintenance","Other"};
                for (int k=0;k<6;k++) {
                    g.setColor(new Color(COLORS[k]));
                    g.fillRoundRect(40+k*196,125,17,17,4,4);
                    text(g,66+k*196,141,19,INK,labels[k]);
                }
                int budget=40+(int)(1200*50/max);
                text(g,Math.min(budget,990),181,17,0xb04442,cn?"50 ms 目标线":"50 ms target");
                text(g,1100,181,17,MUTED,String.format(ROOT,"%6.0f ms/tick",max));
                if(n==0) text(g,40,222,20,INK,cn?"无可用维度":"No dimensions");
                for (int j=0;j<n;j++) {
                    Row r=rows.get(i+j);
                    int y=220+j*135;
                    String name=cn?r.label():r.name();
                    if(name.length()>38) name=name.substring(0,35)+"...";
                    text(g,40,y,23,INK,name);
                    if (r.ticks()==0) {
                        text(g,720,y,21,MUTED,cn?"暂无样本":"No samples");
                        continue;
                    }
                    text(g,700,y,23,INK,String.format(ROOT,"%d ticks    %.2f TPS    %.2f ms/tick",r.ticks(),r.tps(),r.ms()));
                    double[] parts={r.world(),r.packet(),r.connection(),r.send(),r.maintenance(),r.ms()};
                    double sum=0;
                    for(int k=0;k<6;k++) {
                        int x=40+(int)(1200*sum/max);
                        sum=Math.min(r.ms(),sum+parts[k]);
                        g.setColor(new Color(COLORS[k]));
                        g.fillRect(x,y+16,40+(int)(1200*sum/max)-x,26);
                    }
                    g.setColor(new Color(0xb04442));
                    g.fillRect(budget,y+10,2,38);
                    for(int k=0;k<5;k++)
                        text(g,40+180*k,y+76,18,MUTED,String.format(ROOT,"%s %.2f",labels[k],parts[k]));
                    text(g,940,y+76,18,0x3856ae,String.format(ROOT,"ChunkMap.move  %.2f ms",r.move()));
                }
                if(n>0) text(g,40,image.getHeight()-26,18,MUTED,cn?"条长为每拍平均工作耗时。ChunkMap.move 已计入玩家包，不重复相加。":"Bars show mean work per tick. ChunkMap.move is included in packets.");
            } finally { g.dispose(); }
            if(!ImageIO.write(image,"png",folder.resolve("tick-"+(1+i/12)+".png").toFile()))
                throw new IOException("PNG encoder unavailable");
        }
    }
}
