package dev.modzuozhi.boot;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Do not link game or mod classes while Mixin selects transformations. */
public final class TerrainPlugin implements IMixinConfigPlugin {
    public boolean shouldApplyMixin(String target,String mixin){
        String simple=mixin.substring(mixin.lastIndexOf('.')+1);
        if(Boolean.getBoolean("dimensionalripper.experimentalHolderLife")
                && (simple.equals("HolderMachineMixin") || simple.equals("HolderDemandMixin") || simple.equals("LayerMachineMixin")))return true;
        if(Boolean.getBoolean("dimensionalripper.experimentalFullPacket")
                && (simple.equals("ChunkWireMixin") || simple.equals("ChunkPayloadMixin") || simple.equals("SectionCountMixin")))return true;
        if(mixin.endsWith(".LayerMachineMixin") && Boolean.getBoolean("dimensionalripper.experimentalHolderMachine"))return true;
        String flag=switch(mixin.substring(mixin.lastIndexOf('.')+1)){
            case "HolderFenceMixin","HolderStagesMixin","HolderStatusAccess" -> "experimentalHolderLife";
            case "FullPacketMixin","FullPacketSendMixin","BlockTagCopyMixin","HeightCopyMixin" -> "experimentalFullPacket";
            case "HolderMachineMixin","HolderDemandMixin" -> "experimentalHolderMachine";
            case "ChunkWireMixin","ChunkPayloadMixin","SectionCountMixin" -> "experimentalChunkWire";
            case "MoveGridDirtyMixin" -> "experimentalMoveGrid";
            case "TrackingViewMemoMixin" -> "experimentalViewMemo";
            case "PlayerRangeMixin" -> "disablePlayerRange";
            case "LayerMachineMixin" -> "experimentalLayerMachine";
            case "LightLayersMixin" -> "experimentalLightLayers";
            case "SendPlanMixin" -> "disableSendPlan";
            case "TerrainIOMixin","ChunkStorageIOMixin" -> "disableTerrainIO";
            case "UnloadBudgetMixin" -> "disableUnloadBudget";
            default -> null;
        };
        if(flag==null)return true;
        return Boolean.getBoolean("dimensionalripper."+flag)==flag.startsWith("experimental");
    }
    public void onLoad(String pkg){}
    public String getRefMapperConfig(){return null;}
    public void acceptTargets(Set<String> own,Set<String> others){}
    public List<String> getMixins(){return null;}
    public void preApply(String name,ClassNode node,String mixin,IMixinInfo info){}
    public void postApply(String name,ClassNode node,String mixin,IMixinInfo info){}
}
