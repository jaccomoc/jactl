/*
 * Copyright © 2022-2026 James Crawford
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package io.jactl.runtime;

import io.jactl.JactlContext;
import io.jactl.JactlType;
import io.jactl.Triple;

import java.io.Reader;
import java.io.Writer;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;

import static io.jactl.JactlType.*;
import static io.jactl.runtime.Checkpointer.NULL_TYPE;

public class Restorer {
  private byte[]        buf;
  private int           idx;
  private JactlContext  context;

  private int           objTableOffset;
  private Object[]      restoredObjects;
  private boolean[]     pendingRestores;
  private int           mapKeyNestingDepth = 0;

  private CircularBuffer<Triple<Integer,Integer,Object>> toBeProcessed = new CircularBuffer<>(127, true);

  /////////////////
  
  private static Restorer get(JactlContext context, byte[] buf) {
    return new Restorer().init(context, buf);
  }

  private Restorer init(JactlContext context, byte[] buf) {
    this.idx = 0;
    this.context = context;
    this.buf = buf;
    expectCInt(Checkpointer.VERSION, "Bad checkpointer version");
    int numObjects = _readInt(idx);
    if (numObjects > buf.length) {
      throw new IllegalStateException("Corrupt checkpoint: Number of objects " + numObjects + " greater than number of bytes remaining in buffer");
    }
    idx += 4;
    objTableOffset = _readInt(idx);
    if (objTableOffset + numObjects * 4L > buf.length) {
      throw new IllegalStateException("Corrupt checkpoint: Object table offset " + objTableOffset + " and number of objects " + numObjects + " too large for buffer size " + buf.length);
    }
    idx += 4;
    try {
      restoredObjects = new Object[numObjects];
      pendingRestores = new boolean[numObjects];
      return this;
    }
    catch (NegativeArraySizeException e) {
      throw new IllegalStateException("Corrupt checkpoint: " + e, e);
    }
  }

  public JactlContext getContext() {
    return context;
  }

  public static Object restore(JactlContext context, byte[] buf) {
    return restore(context, buf, null, null);
  }

  public static Object restore(JactlContext context, byte[] buf, Reader input, Writer output) {
    Restorer restorer = get(context, buf);
    
    // Create the RuntimeState object and set the JactlContext in case these are needed during restore
    RuntimeState.setState(context, null);
    
    // We checkpoint a three element list (globals, continuation, scriptContext) so
    // restore the globals and scriptContext and return the continuation
    try {
      List restored = (List)restorer.restore();
      RuntimeState.setState(context, (Map<String, Object>) restored.get(0), input, output, restored.size() > 2 ? restored.get(2) : null);
      return restored.get(1);
    }
    catch (IndexOutOfBoundsException|ClassCastException e) {
      throw new IllegalStateException("Corrupt checkpoint: " + e, e);
    }
  }

  private Object restore() {
    Object result = readObject();
    Triple<Integer,Integer,Object> objInfo;
    while ((objInfo = toBeProcessed.remove()) != null) {
      restoreObjectIfNeeded(objInfo.first, objInfo.second, objInfo.third);
    }
    restoredObjects = null;
    return result;
  }

  public JactlType.TypeEnum readTypeEnum() {
    int typeOrd = readCInt();
    return JactlType.TypeEnum.values()[typeOrd];
  }

  public JactlType readType() {
    int typeOrd = readCInt();
    if (typeOrd == JactlType.TypeEnum.NULL_TYPE.ordinal()) {
      return null;
    }
    JactlType type = JactlType.valueOf(JactlType.TypeEnum.values()[typeOrd]);
    if (type.is(ARRAY)) {
      return JactlType.arrayOf(readType());
    }
    else if (type.is(INSTANCE)) {
      return JactlType.createInstanceType(getJactlClass((String)readObject()));
    }
    else if (type.is(CLASS)) {
      return JactlType.createClass(getClassDescriptor((String)readObject()));
    }
    return type;
  }

  public void skipType() {
    int typeOrd = readCInt();
    if (typeOrd == JactlType.TypeEnum.NULL_TYPE.ordinal()) {
      return;
    }
    JactlType.TypeEnum type = JactlType.TypeEnum.values()[typeOrd];
    if (type == JactlType.TypeEnum.ARRAY) {
      skipType();
    }
    else if (type == JactlType.TypeEnum.INSTANCE) {
      idx++;      // Skip ANY
      readCInt(); // Skip objId
    }
  }

  /**
   * Read boolean from buffer
   * @return the boolean value
   */
  public boolean readBoolean() {
    return buf[idx++] != 0;
  }

  public void expectTypeEnum(JactlType.TypeEnum type) {
    int value = buf[idx++];
    if (value != type.ordinal()) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + (idx - 1) + ": expected " + type.ordinal() + " but got " + value);
    }
  }

  public void expectCInt(int expected, String msg) {
    int errIdx = idx;
    int value = readCInt();
    if (value != expected) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + errIdx + ": " + msg + ": expected " + expected + " but got " + value);
    }
  }
  public static String EXPECT_CINT = "expectCInt";

  /**
   * Read byte from buffer
   * @return the byte
   */
  public byte readByte() {
    return buf[idx++];
  }

  /**
   * Read a compress integer from buffer.
   * We use a more compact representation for integers that are usually low values.
   * For large values this is more expensive but if you know that the values will
   * generally be in the low range then this can save bytes for each integer encoded.
   * @return the integer
   */
  public int readCInt() {
    try {
      int num = 0;
      int i   = 0;
      do {
        num += (buf[idx] & 0x7f) << (7 * i++);
      } while ((buf[idx++] & 0x80) != 0);
      return num;
    }
    catch (IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }
  public static String READ_CINT = "readCInt";

  /**
   * Read a compressed long from buffer
   * @return the long
   */
  public long readCLong() {
    try {
      long num = 0;
      int  i   = 0;
      do {
        num += (long) (buf[idx] & 0x7f) << (7 * i++);
      } while ((buf[idx++] & 0x80) != 0);
      return num;
    }
    catch (IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }
  public static String READ_CLONG = "readCLong";

  /**
   * Read a double from buffer
   * @return the double
   */
  public double readDouble() {
    return Double.longBitsToDouble(readLong());
  }

  /**
   * Read a BigDecimal value from buffer with null support
   * @return the BigDecimal
   */
  public BigDecimal readDecimal() {
    if (readTypeEnum() == JactlType.TypeEnum.NULL_TYPE) {
      return null;
    }
    String val = readString();
    return new BigDecimal(val);
  }

  /**
   * Read a BigDecimal value from the buffer where we know null cannot have been encoded
   * @return the BigDecimal
   */
  public BigDecimal readDecimalObj() {
    try {
      String val = readString();
      return new BigDecimal(val);
    }
    catch (NumberFormatException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }

  private int _readInt(int i) {
    try {
      int num = buf[i++] & 0xff;
      num += (buf[i++] & 0xff) << 8;
      num += (buf[i++] & 0xff) << 16;
      num += (buf[i++] & 0xff) << 24;
      return num;
    }
    catch (IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }
  
  /**
   * Read long value from buffer
   * @return the long
   */
  public long readLong() {
    try {
      long num = buf[idx++] & 0xff;
      num += (buf[idx++] & 0xff) << 8;
      num += (buf[idx++] & 0xff) << 16;
      num += (long) (buf[idx++] & 0xff) << 24;
      num += (long) (buf[idx++] & 0xff) << 32;
      num += (long) (buf[idx++] & 0xff) << 40;
      num += (long) (buf[idx++] & 0xff) << 48;
      num += (long) (buf[idx++] & 0xff) << 56;
      return num;
    }
    catch (IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }

  private StringBuffer readStringBuffer() {
    return new StringBuffer(readString());
  }
  
  private StringBuilder readStringBuilder() {
    return new StringBuilder(readString());
  }
  
  private String readString() {
    try {
      int length = readSize();
      StringBuilder sb     = new StringBuilder(length);
      for (int i = 0; i < length; i++) {
        sb.append((char) readCInt());
      }
      return sb.toString();
    }
    catch (NegativeArraySizeException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }

  /**
   * Read object will return the actual object (for primitives) or the shell
   * of the object (created but no fields filled in) for non-primitives.
   * This allows us to deal with circular references. We add the object to a
   * list of objects that need to be fully restored at the end.
   * If the mapKeyNestingDepth is &gt; 0 we will read *and* restore the object.
   * This is used for Maps where we need the full object for the key so that we
   * can determine the hashCode when adding an object to the map. Note that
   * we don't support circular references for map key objects since hashCode
   * will get a stack overflow in these situations anyway.
   * @return the object
   */
  public Object readObject() {
    return readObject(ANY);
  }
  
  public Object readObject(JactlType expectedType) {
    boolean restore = mapKeyNestingDepth > 0;
    
    int ordinal;
    try {
      ordinal = buf[idx++];
      if (ordinal == NULL_TYPE) {
        return null;
      }
    
      // For primitive types we create the object now since they have no further fields that
      // need to be restored.
      TypeEnum type = TypeEnum.values()[ordinal];
      if (!expectedType.is(ANY) && type != TypeEnum.ANY && expectedType.getType() != type) {
        throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": expected " + expectedType.getType() + " but got " + type);
      }
      switch (type) {
        case BOOLEAN:      return buf[idx++] == 0 ? false : true;
        case BYTE:         return readByte();
        case INT:          return readCInt();
        case LONG:         return readCLong();
        case DOUBLE:       return readDouble();
        case DECIMAL:      return readDecimalObj();
        default:           throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": Unexpected type " + ordinal);
        case ANY: // Fall through
      }
    }
    catch (IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }

    int objId = readCInt();
    int oldIdx = idx;
    try {
      // Get offset to object
      idx = _readInt(objTableOffset + objId * 4);
      int objOffset = idx;
      Object restoredObject = restoredObjects[objId];
      if (restoredObject != null) {
        if (restore) {
          restoreObjectIfNeeded(objId, objOffset, restoredObject);
        }
        return restoredObject;
      }
      ordinal = buf[idx++];
      Object result;

      // For non-primitives we create but don't populate the object and return it and add it to
      // list of objects that need to be restored later. This allows us to cater for circular
      // references.
      boolean isRestored = false;
      TypeEnum type     = TypeEnum.values()[ordinal];
      if (!expectedType.is(ANY) && expectedType.getType() != type) {
        throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": expected " + expectedType.getType() + " but got " + type);
      }
      switch (type) {
        // Don't restore since these object types are more like primitives and are restored when we read them
        case STRING:         result = readString();            isRestored = true;   break;
        case STRING_BUFFER:  result = readStringBuffer();      isRestored = true;   break;
        case STRING_BUILDER: result = readStringBuilder();     isRestored = true;   break;

        case MAP:            result = new LinkedHashMap<>();                 break;
        case LIST:           result = new ArrayList<>();                     break;
        case INSTANCE:       result = createInstance();                      break;
        case FUNCTION:       result = JactlMethodHandle.create(readCInt());  break;
        case ARRAY:          result = createArray();                         break;
        case HEAPLOCAL:      result = new HeapLocal();                       break;
        case ITERATOR:       result = JactlIterator.create(readCInt());      break;
        case CONTINUATION:   result = new Continuation();                    break;
        case MATCHER:        result = new RegexMatcher();                    break;
        case BUILTIN:        result = createBuiltinInstance();               break;
        case CLASS:          result = createClass();                         break;
        case NUMBER:
        case ANY:
        case UNKNOWN:
        default:
          throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + " Unexpected type in readObject: " + ordinal);
      }
      restoredObjects[objId] = result;
      if (!isRestored) {
        if (restore) {
          restoreObject(objId, objOffset, result);
        }
        else {
          toBeProcessed.add(Triple.of(objId, objOffset, result));
          pendingRestores[objId] = true;
        }
      }
      return result;
    }
    catch (UnsupportedOperationException|IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: " + e, e);
    }
    catch (IllegalArgumentException e) {
      if (e.getMessage().toLowerCase().contains("corrupt checkpoint")) {
        throw e;
      }
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
    finally {
      idx = oldIdx;
    }
  }

  /**
   * Restore the object if not already restored
   * @param objId      the object id
   * @param objOffset  offset into buffer where object is encoded
   * @param obj        the object to be filled in
   */
  private void restoreObjectIfNeeded(int objId, int objOffset, Object obj) {
    if (!pendingRestores[objId]) {
      // Already done
      return;
    }
    restoreObject(objId, objOffset, obj);
  }
  
  private void restoreObject(int objId, int objOffset, Object obj) {
    pendingRestores[objId] = false;
    int oldIdx = idx;
    try {
      idx = objOffset;

      if (obj instanceof Checkpointable) {
        ((Checkpointable)obj)._$j$restore(this);
      }
      else {
        int ordinal = buf[idx++];
        switch (JactlType.TypeEnum.values()[ordinal]) {
          case MAP:      restoreMap((Map)obj);     break;
          case LIST:     restoreList((List)obj);   break;
          case ARRAY:    restoreArray(obj);        break;
          case CLASS:    break;
          case INSTANCE: break;     // Registered class so already restored
          default:    throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": Unexpected type in readObject: " + ordinal);
        }
      }
    }
    catch (NullPointerException|ClassCastException|IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
    catch (IllegalStateException e) {
      if (e.getMessage().toLowerCase().contains("corrupt checkpoint")) {
        throw e;
      }
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
    finally {
      idx = oldIdx;
    }
  }

  private int readSize() {
    return readSize(false);
  }
  
  private int readSize(boolean isBooleanSize) {
    int size = readCInt();
    int adjustedSize = size / (isBooleanSize ? 8 : 1);
    if (adjustedSize > buf.length - idx) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": Size " + adjustedSize + " exceeds remaining bytes in buffer (" + (buf.length-idx) + ")");
    }
    if (size < 0) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": Size " + size + " is negative");
    }
    return size;
  }
  
  void restoreMap(Map map) {
    int size = readSize();
    for (int i = 0; i < size; i++) {
      Object key;
      try {
        mapKeyNestingDepth++;
        key = readObject();
      }
      finally {
        mapKeyNestingDepth--;
      }
      map.put(key, readObject());
    }
  }

  private void restoreList(List list) {
    int size = readSize();
    for (int i = 0; i < size; i++) {
      list.add(readObject());
    }
  }

  private void readBooleanArr(boolean[] arr) {
    try {
      int size = readSize(true);
      int b    = 0;
      for (int i = 0; i < size; i++) {
        if ((i & 7) == 0) {
          b = buf[idx++];
        }
        arr[i] = (b & 0x1) != 0;
        b >>>= 1;
      }
    }
    catch (IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }

  private void readByteArr(byte[] arr) {
    try {
      int size = readSize();
      System.arraycopy(buf, idx, arr, 0, size);
      idx += size;
    }
    catch (IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }

  private void readIntArr(int[] arr) {
    int size = readSize();
    for (int i = 0; i < size; i++) {
      arr[i] = readCInt();
    }
  }

  private void readLongArr(long[] arr) {
    int size = readSize();
    for (int i = 0; i < size; i++) {
      arr[i] = readCLong();
    }
  }

  private void readDoubleArr(double[] arr) {
    int size = readSize();
    for (int i = 0; i < size; i++) {
      arr[i] = readDouble();
    }
  }

  private void readObjectArr(Object[] arr) {
    int size = readSize();
    for (int i = 0; i < size; i++) {
      arr[i] = readObject();
    }
  }

  private Object createArray() {
    try {
      int numDimensions = buf[idx++];
      int[]     dimensions = new int[numDimensions];
      JactlType type       = readType();
      int       size       = readSize(type.getType() == TypeEnum.BOOLEAN);
      dimensions[0] = size;
      switch (type.getType()) {
        case BOOLEAN:    return Array.newInstance(boolean.class, dimensions);
        case BYTE:       return Array.newInstance(byte.class, dimensions);
        case INT:        return Array.newInstance(int.class, dimensions);
        case LONG:       return Array.newInstance(long.class, dimensions);
        case DOUBLE:     return Array.newInstance(double.class, dimensions);
        case DECIMAL:    return Array.newInstance(BigDecimal.class, dimensions);
        case STRING:     return Array.newInstance(String.class, dimensions);
        case LIST:       return Array.newInstance(List.class, dimensions);
        case MAP:        return Array.newInstance(Map.class, dimensions);
        case INSTANCE:   return Array.newInstance(getJactlClass(type.getInternalName()), dimensions);
        case FUNCTION:   return Array.newInstance(JactlMethodHandle.class, dimensions);
        default:         return Array.newInstance(Object.class, dimensions);
      }
    }
    catch (NegativeArraySizeException|IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }
  
  private void restoreArray(Object arr) {
    try {
      int       numDimensions = buf[idx++];
      JactlType type          = readType();
      if (numDimensions == 1) {
        switch (type.getType()) {
          case BOOLEAN:    readBooleanArr((boolean[])arr);     break;
          case BYTE:       readByteArr((byte[])arr);           break;
          case INT:        readIntArr((int[])arr);             break;
          case LONG:       readLongArr((long[])arr);           break;
          case DOUBLE:     readDoubleArr((double[])arr);       break;
          default:         readObjectArr((Object[])arr);       break;
        }
      }
      else {
        int size = readSize();
        for (int i = 0; i < size; i++) {
          Array.set(arr, i, readObject());
        }
      }
    }
    catch (ArrayStoreException|IllegalArgumentException|IndexOutOfBoundsException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }

  private Object createBuiltinInstance() {
    try {
      Class clss = BuiltinFunctions.getClass(readCInt());
      return newInstance(clss);
    }
    catch (IllegalStateException e) {
      throw new IllegalStateException("Corrupt checkpoint: Near offset " + idx + ": " + e, e);
    }
  }

  private Class createClass() {
    String internalClassName = (String)readObject();
    return getJactlClass(internalClassName);
  }

  private Object createInstance() {
    String internalClassName = (String)readObject(STRING);
    Class  clss              = getJactlClass(internalClassName);
    if (JactlObject.class.isAssignableFrom(clss)) {
      return newInstance(clss);
    }
    Function<Restorer,Object> restoreFn = context.getRegisteredClasses().getRestorer(clss);
    if (restoreFn == null) {
      throw new IllegalStateException("Cannot restore: could not locate a registered restore function for " + internalClassName);
    }
    return restoreFn.apply(this);
  }

  private Object newInstance(Class clss) {
    try {
      MethodHandle constructor = context.getConstructor(clss);
      return constructor.invoke();
    }
    catch (Throwable e) {
      throw new IllegalStateException("Error trying to construct object of type " + clss.getName(), e);
    }
  }

  public Class getJactlClass(String internalName) {
    Class clss = context.getClass(internalName);
    if (clss == null) {
      clss = context.getRegisteredClasses().findClassByInternalJavaName(internalName);
    }
    if (clss == null) {
      throw new IllegalStateException("Unknown class: " + internalName + " (corrupt checkpoint or script/class was not compiled where checkpoint is being restored)");
    }
    return clss;
  }
  
  public JactlClassDescriptor getClassDescriptor(String internalName) {
    return context.getClassDescriptor(internalName);
  }
}
