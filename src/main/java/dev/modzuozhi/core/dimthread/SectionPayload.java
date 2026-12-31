package dev.modzuozhi.core.dimthread;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.*;

/** Copy only owner-held data. Never retain a chunk, section, block entity or connection. */
public record SectionPayload(short count,PalettedContainer<?> blocks,PalettedContainer<?> biomes) {
    public static Runnable snapshot(LevelChunk chunk,byte[] bytes){
        var sections=chunk.getSections();
        SectionPayload[] payload=new SectionPayload[sections.length];
        for(int i=0;i<sections.length;i++){
            var section=sections[i];
            if(section.getClass()!=LevelChunkSection.class ||
                    section.getStates().getClass()!=PalettedContainer.class ||
                    !(section.getBiomes() instanceof PalettedContainer<?> biome) ||
                    biome.getClass()!=PalettedContainer.class ||
                    !((Object)section instanceof PacketWork.Section counts))return null;
            payload[i]=new SectionPayload(counts.modzuozhi$count(),section.getStates().copy(),biome.copy());
        }
        return ()->encode(payload,bytes);
    }
    private static void encode(SectionPayload[] sections,byte[] bytes){
        var out=new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes).writerIndex(0));
        try{
            for(var section:sections){
                out.writeShort(section.count);
                section.blocks.write(out);
                section.biomes.write(out);
            }
            if(out.writerIndex()!=bytes.length)throw new IllegalStateException("section payload size mismatch");
        }finally{out.release();}
    }
}
