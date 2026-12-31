package dev.modzuozhi.core.dimthread;
import it.unimi.dsi.fastutil.objects.AbstractObjectCollection;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.BitSet;
import java.util.NoSuchElementException;

public final class GridView extends AbstractObjectCollection<Object> {
    private final MoveGrid grid;
    private final BitSet included;
    public GridView(MoveGrid grid,BitSet included){this.grid=grid;this.included=included;}
    @Override public int size(){return included.cardinality();}
    @Override public ObjectIterator<Object> iterator(){
        return new ObjectIterator<>(){
            int next=included.nextSetBit(0);
            public boolean hasNext(){return next>=0;}
            public Object next(){
                if(next<0)throw new NoSuchElementException();
                Object item=grid.entry(next);
                next=included.nextSetBit(next+1);
                return item;
            }
        };
    }
}
