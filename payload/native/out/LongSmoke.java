import java.nio.*;
import java.lang.reflect.Field;
import com.ce2apk.core.Native;
public class LongSmoke {
 public static void main(String[] args) throws Exception {
  System.load("/data/local/tmp/libLongSmoke.so");
  ByteBuffer buf=ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
  Field f=Buffer.class.getDeclaredField("address");
  f.setAccessible(true);
  long a=f.getLong(buf), v=0x70123456789abcd1L;
  if(Native.writeLong(a,3,v)!=1 || buf.getLong(0)!=v || Native.writeLong(a,2,v)!=0) throw new Error("write");
  long n=Native.scanFirstLong(3,8,0,v,0);
  if(n<1) throw new Error("first "+n);
  buf.putLong(0,v+1);
  long k=Native.scanNextLong(0,v+1);
  if(k<1) throw new Error("next "+k);
  for(long x:Native.resultAddrs(0,(int)k)) if(x==a){ System.out.println("JNI long PASS "+n+" -> "+k); return; }
  throw new Error("addr");
 }
}
