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

package io.jactl;

import io.jactl.compiler.JactlClassLoader;
import io.jactl.runtime.*;
import org.objectweb.asm.Type;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

/**
 * JactlType objects are used to represent different types at compile time. They should not be used
 * at runtime.
 * <p>Types can be compared using is(type,...) which returns true if the type matches any of the supplied
 * types. Types are checked by using the static constant fields BOOLEAN, INT, LONG, etc rather than
 * referring to the enum type.</p>
 * <p>Note that types should not be compared using '==' even though most of the time this will work since
 * for INSTANCE/CLASS types we create new JactlType objects each time. There is also a DelegatingJactlType
 * class which wraps a JactlType and delegates calls to it which means that '==' would fail for these objects
 * as well.</p>
 * <p>For variables/fields defined as 'var' fields we don't know their type up front but need to infer the
 * type from their initialiser expression. For these situations we create a new DelegatingJactlType object of
 * type UNKNOWN. The object has an embedded Expr and will delegate to the Expr.type object once known. This
 * Expr.type starts off as null but once the Resolver has resolved types and variables it will have an actual
 * type that the DelegatingJactlType will start delegating to.</p>
 */
public class JactlType extends JactlUserDataHolder {

  public enum TypeEnum {
    BOOLEAN,
    BYTE,
    INT,
    LONG,
    DOUBLE,
    DECIMAL,
    STRING,
    MAP,
    LIST,
    INSTANCE,
    CLASS,
    ANY,
    FUNCTION,
    ARRAY,

    // internal use only
    HEAPLOCAL,
    ITERATOR,
    NUMBER,
    MATCHER,
    CONTINUATION,
    NULL_TYPE,
    STRING_BUFFER,
    STRING_BUILDER,
    NAMED_ARGS_MAP,
    VOID,
    
    // For host class method calls only
    CHAR,
    SHORT,
    FLOAT,
    
    OPTIONAL,       // Used for "for" variables which may have already been declared
    BUILTIN,        // Used during checkpoint/restore
    UNKNOWN         // Used as placeholder for "var" until we know type of initialiser for a variable
  }

  public static JactlType BOOLEAN       = createPrimitive(TypeEnum.BOOLEAN);
  public static JactlType BOXED_BOOLEAN = createBoxedType(TypeEnum.BOOLEAN);
  public static JactlType BYTE          = createPrimitive(TypeEnum.BYTE);
  public static JactlType BOXED_BYTE    = createBoxedType(TypeEnum.BYTE);
  public static JactlType INT           = createPrimitive(TypeEnum.INT);
  public static JactlType BOXED_INT     = createBoxedType(TypeEnum.INT);
  public static JactlType LONG          = createPrimitive(TypeEnum.LONG);
  public static JactlType BOXED_LONG    = createBoxedType(TypeEnum.LONG);
  public static JactlType DOUBLE        = createPrimitive(TypeEnum.DOUBLE);
  public static JactlType BOXED_DOUBLE  = createBoxedType(TypeEnum.DOUBLE);
  public static JactlType DECIMAL       = createRefType(TypeEnum.DECIMAL);
  public static JactlType STRING        = createRefType(TypeEnum.STRING);
  public static JactlType MAP           = createRefType(TypeEnum.MAP);
  public static JactlType LIST          = createRefType(TypeEnum.LIST);
  public static JactlType ARRAY         = createRefType(TypeEnum.ARRAY);
  public static JactlType ANY           = createRefType(TypeEnum.ANY);
  public static JactlType FUNCTION      = createRefType(TypeEnum.FUNCTION);

  public static JactlType VOID           = createRefType(TypeEnum.VOID);
  public static JactlType HEAPLOCAL      = createRefType(TypeEnum.HEAPLOCAL);
  public static JactlType OBJECT_ARR     = JactlType.arrayOf(ANY);
  public static JactlType LONG_ARR       = JactlType.arrayOf(LONG);
  public static JactlType STRING_ARR     = JactlType.arrayOf(STRING);
  public static JactlType ITERATOR       = createRefType(TypeEnum.ITERATOR);
  public static JactlType NUMBER         = createRefType(TypeEnum.NUMBER);
  public static JactlType MATCHER        = createRefType(TypeEnum.MATCHER);
  public static JactlType CONTINUATION   = createRefType(TypeEnum.CONTINUATION);
  public static JactlType CLASS          = createRefType(TypeEnum.CLASS);
  public static JactlType UNKNOWN        = createRefType(TypeEnum.UNKNOWN);
  public static JactlType OPTIONAL       = createRefType(TypeEnum.OPTIONAL);
  public static JactlType STRING_BUILDER = createRefType(TypeEnum.STRING_BUILDER);
  
  public static JactlType CHAR           = createPrimitive(TypeEnum.CHAR);
  public static JactlType BOXED_CHAR     = createBoxedType(TypeEnum.CHAR);
  public static JactlType SHORT          = createPrimitive(TypeEnum.SHORT);
  public static JactlType BOXED_SHORT    = createBoxedType(TypeEnum.SHORT);
  public static JactlType FLOAT          = createPrimitive(TypeEnum.FLOAT);
  public static JactlType BOXED_FLOAT    = createBoxedType(TypeEnum.FLOAT);

  static final HashMap<Class<?>, JactlType> typeCache = new HashMap() {{
    put(boolean.class, BOOLEAN);
    put(Boolean.class, BOXED_BOOLEAN);
    put(byte.class, BYTE);
    put(Byte.class, BOXED_BYTE);
    put(int.class, INT);
    put(Integer.class, BOXED_INT);
    put(long.class, LONG);
    put(Long.class, BOXED_LONG);
    put(double.class, DOUBLE);
    put(Double.class, BOXED_DOUBLE);
    put(BigDecimal.class, DECIMAL);
    put(String.class, STRING);
    put(JactlMethodHandle.class, FUNCTION);
    put(HeapLocal.class, HEAPLOCAL);
    put(JactlIterator.class, ITERATOR);
    put(Number.class, NUMBER);
    put(RegexMatcher.class, MATCHER);
    put(Continuation.class, CONTINUATION);
    put(Object.class, ANY);
    put(Class.class, CLASS);
    put(void.class, VOID);
    put(Void.class, VOID);
    
    // Support additional primitives for host class methods
    put(char.class, CHAR);
    put(Character.class, BOXED_CHAR);
    put(short.class, SHORT);
    put(Short.class, BOXED_SHORT);
    put(float.class, FLOAT);
    put(Float.class, BOXED_FLOAT);
  }};

  private static final Class<?>[] JACTL_VALUE_CLASSES = {
    String.class, Boolean.class, Byte.class, Integer.class, Long.class, Double.class, BigDecimal.class,
    ArrayList.class, LinkedHashMap.class, Character.class, Short.class, Float.class
  };  
  
  public static JactlType INSTANCE       = createInstanceType(JactlClassDescriptor.getJactlObjectDescriptor());

  public static JactlType ARRAY_LIST      = createHostClass(java.util.ArrayList.class, null).createInstanceType();
  public static JactlType LINKED_HASH_MAP = createHostClass(java.util.LinkedHashMap.class, null).createInstanceType();
  
  private TypeEnum type;
  private boolean  boxed;
  private boolean  isRef;
  private int slotsNeeded;

  // Used for INSTANCE and CLASS types
  private Class   javaClass   = null;
  private boolean isHostClass = false;  // true if allowHostClass is true and this is a host class
  private boolean isRegisteredType = false;
  private String          internalName    = null;
  private ClassDescriptor classDescriptor = null;
  private List<Expr>      classNameExprs  = null;  // Unresolved className which resolves to classDescriptor

  // For array types
  private JactlType       arrayType       = null;

  private Type            classType       = null;
  
  protected JactlType() {}

  private JactlType(TypeEnum type, boolean boxed, boolean isRef, int slotsNeeded) {
    this.type = type;
    this.boxed = boxed;
    this.isRef = isRef;
    this.slotsNeeded = slotsNeeded;
  }
    
  private JactlType(TypeEnum type, boolean boxed, boolean isRef) {
    this(type, boxed, isRef, 1);
  }

  public static JactlType builtinTypeFromClass(Class<?> clss) {
    return typeCache.get(clss);
  }

  private static JactlType createPrimitive(TypeEnum type) {
    return new JactlType(type, false, false, type == TypeEnum.LONG || type == TypeEnum.DOUBLE ? 2 : 1);
  }
  private static JactlType createBoxedType(TypeEnum type) {
    return new JactlType(type, true, true);
  }
  private static JactlType createRefType(TypeEnum type) {
    return new JactlType(type, false, true);
  }

  public static JactlType arrayOf(JactlType type) {
    JactlType arrType = createRefType(TypeEnum.ARRAY);
    arrType.arrayType = type;
    return arrType;
  }

  /**
   * Create instance type from class type
   * @param clss  the Java class representing the instance type
   * @return a mew JactlType of type INSTANCE
   */
  public static JactlType createInstanceType(Class clss) {
    JactlType type    = createRefType(TypeEnum.INSTANCE);
    type.internalName = Type.getInternalName(clss);
    type.javaClass = clss;
    return type;
  }
  public static JactlType createInstanceType(Class clss, boolean isHostClass, JactlContext context) {
    JactlType type = createInstanceType(clss);
    type.isHostClass = isHostClass;
    type.classDescriptor = new HostClassDescriptor(clss, type, context);
    return type;
  }
  
  public Class<?> getJavaClass() {
    return javaClass;
  }
  
  public boolean isJactlClass() {
    return is(INSTANCE,CLASS) && !isHostClass && !isRegisteredType;
  }
  
  public boolean isHostClass() {
    return isHostClass;
  }

  public void isRegisteredType(boolean value) {
    isRegisteredType = value;
  }
  
  public boolean isRegisteredType() {
    return isRegisteredType;
  }
  
  public boolean isJactlObject() {
    return is(INSTANCE) && !isHostClass() && !isRegisteredType();
  }
  
  /**
   * Create instance type from class type
   * @param descriptor  the ClassDescriptor for the class
   * @return a mew JactlType of type INSTANCE
   */
  public static JactlType createInstanceType(ClassDescriptor descriptor) {
    JactlType type       = createRefType(TypeEnum.INSTANCE);
    type.classDescriptor = descriptor;
    type.internalName    = descriptor == null ? null : type.classDescriptor.getInternalName();
    if (descriptor instanceof HostClassDescriptor) {
      type.isHostClass = true;
    }
    else if (descriptor.isRegisteredClass()) {
      type.isRegisteredType = true;
    }
    return type;
  }

  public static JactlType createInstanceType(List<Expr> className, JactlContext context) {
    if (className.size() == 1 && className.get(0) instanceof Expr.ClassPath) {
      Expr.ClassPath classPathExpr = (Expr.ClassPath) className.get(0);
      if (classPathExpr.hostClass != null) {
        JactlType type = createInstanceType(classPathExpr.hostClass);
        type.isHostClass = true;
        type.classDescriptor = new HostClassDescriptor(classPathExpr.hostClass, type, context);
        return type;
      }
    }
    JactlType type = createRefType(TypeEnum.INSTANCE);
    type.classNameExprs = className;
    return type;
  }

  public static JactlType createClass(List<Expr> className, JactlContext context) {
    JactlType classType = createInstanceType(className, context);
    classType.type = TypeEnum.CLASS;
    return classType;
  }
  
  public static JactlType createHostClass(Class<?> hostClass, JactlContext context) {
    JactlType type = createRefType(TypeEnum.CLASS);
    type.type = TypeEnum.CLASS;
    type.isHostClass = true;
    type.javaClass = hostClass;
    type.internalName    = Type.getInternalName(hostClass);
    type.classDescriptor = new HostClassDescriptor(hostClass, type, context);
    return type;
  }

  // Create instance type from class type
  public JactlType createInstanceType() {
    if (isHostClass()) {
      JactlType type = createInstanceType(javaClass);
      type.isHostClass     = true;
      type.javaClass       = javaClass;
      type.internalName    = Type.getInternalName(javaClass);
      type.classDescriptor = new HostClassDescriptor(javaClass, type, null);
      return type;
    }
    if (!is(CLASS)) {
      throw new IllegalStateException("Internal error: unexpected type " + this);
    }
    JactlType type = createInstanceType(getClassDescriptor());
    if (isRegisteredType()) {
      type.isRegisteredType(true);
    }
    return type;
  }

  public static JactlType createClass(ClassDescriptor descriptor) {
    JactlType classType = createInstanceType(descriptor);
    classType.type = TypeEnum.CLASS;
    return classType;
  }
  
  public static JactlType createUnknown() {
    return new DelegatingJactlType(UNKNOWN);
  }

  public void typeDependsOn(Expr expr) {
    throw new IllegalStateException("Internal error: typeDependsOn() should only be invoke on UNKNOWN types not " + this);
  }

  public void typeDependsOnElementOf(Expr expr) {
    throw new IllegalStateException("Internal error: typeDependsOnElementOf() should only be invoke on UNKNOWN types not " + this);
  }

  public TypeEnum getType() {
    return type;
  }
  
  public int slotsNeeded() {
    return slotsNeeded;
  }

  /**
   * Return true if type is a boxed primitive type
   * @return true if boxed primitive
   */
  public boolean isBoxed() {
    return boxed;
  }

  /**
   * Create a JactlType from a TokenType
   * @param tokenType  the TokenType
   * @return the static object for the corresponding JactlType
   */
  public static JactlType valueOf(TokenType tokenType) {
    switch (tokenType) {
      case BOOLEAN:    return BOOLEAN;
      case BYTE:       return BYTE;
      case INT:        return INT;
      case LONG:       return LONG;
      case DOUBLE:     return DOUBLE;
      case DECIMAL:    return DECIMAL;
      case STRING:     return STRING;
      case MAP:        return MAP;
      case LIST:       return LIST;
      case DEF:        return ANY;
      case OBJECT:     return ANY;
      case VAR:        return createUnknown();
      default:  throw new IllegalStateException("Internal error: unexpected token " + tokenType);
    }
  }

  /**
   * Return the TokenType that would generate this JactlType
   * @return the TokenType
   */
  public TokenType tokenType() {
    switch (this.type) {
      case BOOLEAN:    return TokenType.BOOLEAN;
      case BYTE:       return TokenType.BYTE;
      case INT:        return TokenType.INT;
      case LONG:       return TokenType.LONG;
      case DOUBLE:     return TokenType.DOUBLE;
      case DECIMAL:    return TokenType.DECIMAL;
      case STRING:     return TokenType.STRING;
      case MAP:        return TokenType.MAP;
      case LIST:       return TokenType.LIST;
      case ANY:        return TokenType.DEF;
      case FUNCTION:   return TokenType.DEF;
      case NUMBER:     return TokenType.NUMBER;
      case UNKNOWN:    return TokenType.VAR;
      default:         return TokenType.VAR;
      //default: throw new IllegalStateException("Internal error: unexpected type " + this.type);
    }
  }

  /**
   * Return the TokenType for the constant that would generate this JactlType
   * @param value  the constant value for which we need a token type (used for BOOLEAN)
   * @return the token type
   */
  public TokenType constTokenType(Object value) {
    switch (this.type) {
      case BOOLEAN:    return (boolean)value ? TokenType.TRUE : TokenType.FALSE;
      case BYTE:       return TokenType.BYTE_CONST;
      case INT:        return TokenType.INTEGER_CONST;
      case LONG:       return TokenType.LONG_CONST;
      case DOUBLE:     return TokenType.DOUBLE_CONST;
      case DECIMAL:    return TokenType.DECIMAL_CONST;
      case STRING:     return TokenType.STRING_CONST;
      case MAP:        return TokenType.MAP;
      case LIST:       return TokenType.LIST;
      case ANY:        return TokenType.DEF;
      default: throw new IllegalStateException("Internal error: unexpected type " + this.type);
    }
  }

  public static JactlType valueOf(TypeEnum type) {
    switch (type) {
      case BOOLEAN:      return BOOLEAN;
      case BYTE:         return BYTE;
      case INT:          return INT;
      case LONG:         return LONG;
      case DOUBLE:       return DOUBLE;
      case DECIMAL:      return DECIMAL;
      case STRING:       return STRING;
      case MAP:          return MAP;
      case LIST:         return LIST;
      case INSTANCE:     return INSTANCE;
      case CLASS:        return CLASS;
      case ANY:          return ANY;
      case FUNCTION:     return FUNCTION;
      case ARRAY:        return ARRAY;
      case HEAPLOCAL:    return HEAPLOCAL;
      case ITERATOR:     return ITERATOR;
      case NUMBER:       return NUMBER;
      case MATCHER:      return MATCHER;
      case CONTINUATION: return CONTINUATION;
      case UNKNOWN:      return UNKNOWN;
    }
    throw new IllegalStateException("Unknown type: " + type);
  }

  public boolean isRef() {
    return isRef;
  }

  public boolean isNumeric() {
    switch (this.type) {
      case BYTE: case INT: case SHORT: case LONG: case FLOAT: case DOUBLE: case DECIMAL: case NUMBER:
        return true;
      default:
        return false;
    }
  }

  public boolean isSimple() {
    return isNumeric() || is(STRING);
  }

  public boolean isPrimitive() {
    return !isRef;
  }

  public JactlType boxed() {
    switch (getType()) {
      case BOOLEAN:   return BOXED_BOOLEAN;
      case BYTE:      return BOXED_BYTE;
      case CHAR:      return BOXED_CHAR;
      case SHORT:     return BOXED_SHORT;
      case INT:       return BOXED_INT;
      case LONG:      return BOXED_LONG;
      case FLOAT:     return BOXED_FLOAT;
      case DOUBLE:    return BOXED_DOUBLE;
      default: return this;
    }
  }

  public JactlType unboxed() {
    switch (getType()) {
      case BOOLEAN:   return BOOLEAN;
      case BYTE:      return BYTE;
      case CHAR:      return CHAR;
      case SHORT:     return SHORT;
      case INT:       return INT;
      case LONG:      return LONG;
      case FLOAT:     return FLOAT;
      case DOUBLE:    return DOUBLE;
      default: return this;
    }
  }

  /**
   * Check if type is one of the supplied types .
   * Just checks for ENUM type. Does not check instance/class type.
   * @param types array of types
   * @return true if type is one of the types
   */
  public boolean is(JactlType... types) {
    for (JactlType type: types) {
      if (typeMatches(type)) {
        return true;
      }
    }
    return false;
  }
  
  public boolean is(JactlType type) {
    return typeMatches(type);
  }
  
  public boolean is(JactlType type1, JactlType type2) {
    return typeMatches(type1) || typeMatches(type2);
  }

  public boolean is(JactlType type1, JactlType type2, JactlType type3) {
    return typeMatches(type1) || typeMatches(type2) || typeMatches(type3);
  }

  public boolean is(JactlType type1, JactlType type2, JactlType type3, JactlType type4) {
    return typeMatches(type1) || typeMatches(type2) || typeMatches(type3) || typeMatches(type4);
  }

  public boolean is(JactlType type1, JactlType type2, JactlType type3, JactlType type4, JactlType type5) {
    return typeMatches(type1) || typeMatches(type2) || typeMatches(type3) || typeMatches(type4) || typeMatches(type5);
  }

  public boolean is(JactlType type1, JactlType type2, JactlType type3, JactlType type4, JactlType type5, JactlType type6) {
    return typeMatches(type1) || typeMatches(type2) || typeMatches(type3) || typeMatches(type4) || typeMatches(type5) || typeMatches(type6);
  }

  public boolean isIterable() {
    return is(ITERATOR, ARRAY, STRING, LIST, MAP, ANY) || isNumeric();
  }
  
  private boolean typeMatches(JactlType type) {
    if (this == type) return true;
    type = type.getDelegate();
    if (this == type) {
      return true;
    }
    // Can't use == for INSTANCE/CLASS type since we create a new one for each class
    if (this.type == TypeEnum.INSTANCE && type.type == TypeEnum.INSTANCE) {
      return true;
    }
    if (this.type == TypeEnum.CLASS && type.type == TypeEnum.CLASS) {
      return true;
    }
    if (this.type == TypeEnum.ARRAY && type.type == TypeEnum.ARRAY) {
      if (this.getArrayElemType() == null || type.getArrayElemType() == null || this.getArrayElemType().is(type.getArrayElemType())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Check if type is one of the supplied types ignoring whether
   * any type is boxed (allows quick check for INT, LONG, etc
   * without having to worry about checking whether either type
   * is boxed).
   * @param types  list of JactlTypes to compare to
   * @return true if type is one of the types in the list
   */
  public boolean isBoxedOrUnboxed(JactlType... types) {
    for (JactlType type: types) {
      type = type.getDelegate();
      if (this.type == type.type) {
        return true;
      }
    }
    return false;
  }

  protected JactlType getDelegate() {
    return this;
  }

  /**
   * Type of elements in the array
   * @return the element type
   */
  public JactlType getArrayElemType() { return arrayType; }

  ///////////////////////////////////////

  private static class TypePair {
    JactlType t1; JactlType t2;
    TypePair(JactlType t1, JactlType t2) { this.t1 = t1; this.t2 = t2; }

    @Override
    public boolean equals(Object obj) {
      if (obj instanceof TypePair) {
        // Order is unimportant
        return ((TypePair)obj).t1 == t1 && ((TypePair)obj).t2 == t2 ||
               ((TypePair)obj).t1 == t2 && ((TypePair)obj).t2 == t1;
      }
      return false;
    }

    @Override
    public int hashCode() {
      // Need to make sure that hashcode is not dependent on order of t1, t2
      return t1.hashCode() + t2.hashCode();
    }
  }

  private static List                            resultTypes = Utils.listOf(
    new TypePair(BYTE,    INT),       INT,
    new TypePair(BYTE,    LONG),      LONG,
    new TypePair(BYTE,    DOUBLE),    DOUBLE,
    new TypePair(BYTE,    DECIMAL),   DECIMAL,
    new TypePair(BYTE,    STRING),    STRING,
    new TypePair(BYTE,    ANY),       ANY,

    new TypePair(INT,     LONG),      LONG,
    new TypePair(INT,     DOUBLE),    DOUBLE,
    new TypePair(INT,     DECIMAL),   DECIMAL,
    new TypePair(INT,     STRING),    STRING,
    new TypePair(INT,     ANY),       ANY,

    new TypePair(DOUBLE,   LONG),     DOUBLE,
    new TypePair(DOUBLE,   DECIMAL),  DECIMAL,
    new TypePair(DOUBLE,   STRING),   STRING,
    new TypePair(DOUBLE,   ANY),      ANY,

    new TypePair(DECIMAL,  LONG),     DECIMAL,
    new TypePair(DECIMAL,  STRING),   STRING,
    new TypePair(DECIMAL,  ANY),      ANY,

    new TypePair(STRING,   BOOLEAN),  STRING,
    new TypePair(STRING,   LONG),     STRING,
    new TypePair(STRING,   ANY),      ANY,
    new TypePair(LIST,     ITERATOR), LIST
  );
  private static final Map<TypePair, JactlType> resultMap   = new HashMap<>();
  static {
    for (Iterator it = resultTypes.iterator(); it.hasNext(); ) {
      resultMap.put((TypePair)it.next(), (JactlType)it.next());
    }
  }

  /**
   * In an expression with two operands determine the resulting type of the expression.
   * @param type1    type of operand1
   * @param operator the operator
   * @param type2    type of operand2
   * @return resulting type
   */
  public static JactlType result(JactlType type1, Token operator, JactlType type2) {
    type1 = type1.getDelegate().unboxed();
    type2 = type2.getDelegate().unboxed();
    
    switch (operator.getType()) {
      case IN:
      case BANG_IN: {
        if (!type2.is(ANY,STRING,LIST,MAP,ITERATOR)) {
          throw new CompileError("Type " + type2 + " is not a valid type for right-hand side of '" + operator.getChars() + "'", operator);
        }
        return BOOLEAN;
      }

      case EQUAL_EQUAL:
      case BANG_EQUAL:
      case TRIPLE_EQUAL:
      case BANG_EQUAL_EQUAL:
      case AMPERSAND_AMPERSAND:
      case PIPE_PIPE: {
        return BOOLEAN;
      }
      
      case BANG:
      case LESS_THAN:
      case LESS_THAN_EQUAL:
      case GREATER_THAN:
      case GREATER_THAN_EQUAL:
      case INSTANCE_OF:
      case BANG_INSTANCE_OF:
      case QUESTION_QUESTION: {
        // Boolean comparisons
        if (type1.is(ANY) || type2.is(ANY))                              { return BOOLEAN; }
        if (type1.isNumeric() && type2.isNumeric())                      { return BOOLEAN; }
        if (type1.is(BOOLEAN,STRING) && type1.equals(type2))             { return BOOLEAN; }
        throw new CompileError("Type " + type1 + " cannot be compared to " + type2, operator);
      }

      case COMPARE: {
        if (type1.is(BOOLEAN,STRING,ANY,LIST) &&
            type2.is(BOOLEAN,STRING,ANY,LIST) &&
            (type1.is(ANY,type2) || type2.is(ANY,type1)))        { return INT;     }
        if (type1.isNumeric() && type2.isNumeric())              { return INT;     }
        if (type1.isNumeric() && type2.is(ANY))                  { return INT;     }
        if (type2.isNumeric() && type1.is(ANY))                  { return INT;     }
        throw new CompileError("Cannot compare objects of type " + type1 + " and " + type2, operator);
      }
      
      case EQUAL_GRAVE:
      case BANG_GRAVE: {
        if (type1.is(ANY,STRING) && type2.is(ANY,STRING))           { return BOOLEAN;   }
        throw new CompileError("Cannot do regex match on types " + type1 + " and " + type2, operator);
      }

      case PLUS:
      case MINUS: {
        if (type1.is(ANY))                 { return ANY;       }
        if (operator.is(TokenType.PLUS)) {
          if (type1.is(STRING))                     { return STRING;    }
          if (type1.is(LIST, ITERATOR))             { return LIST;      }
          if (type1.is(MAP) && type2.is(MAP, ANY))  { return MAP;       }
        }
        if (operator.is(TokenType.MINUS) && type1.is(MAP) && type2.is(MAP, LIST, ANY)) { 
          return MAP;
        }
        if (type1.is(MAP)) {
          throw new CompileError("Cannot " + (operator.is(TokenType.PLUS) ? "add" : "subtract") + " " + type2
                                 + (operator.is(TokenType.PLUS) ? " to " : " from ") + "Map", operator);
        }
        break;
      }
      
      case STAR: {
        if (type1.is(STRING) && (type2.isNumeric() || type2.is(ANY)))  { return STRING;    }
        break;
      }
        
      case LEFT_SQUARE:
      case QUESTION_SQUARE: {
        if (type1.is(STRING))                                         { return STRING;    }
        break;
      }
        
      case EQUAL: {
        if (type1 == type2)                                         { return type1; }
        if (!type2.isCastableTo(type1)) {
          throw new CompileError("Right-hand operand of type " + type2 + " cannot be converted to " + type1, operator);
        }
        return type1;
      }
        
      case QUESTION: {
        if (type1 == type2)                                         { return type1; }
        if (type1.is(ANY) || type2.is(ANY))                         { return ANY; }
        JactlType result = resultType(type1, type2);
        if (result != null )                                        { return result; }
        return JactlType.commonSuperType(type1, type2);
      }
      
      case QUESTION_COLON:
        return commonSuperType(type1, type2);

      case DOUBLE_LESS_THAN: {
        if (type1.is(LIST,ITERATOR))                             { return LIST; }
        if (type1.is(ANY))                                       { return ANY;  }
        break;
      }
    }

    // Only numeric operations left so must have numeric (or ANY) operands
    checkIsNumeric(type1, "left", operator);
    checkIsNumeric(type2, "right", operator);

    // Check for bit manipulation operations which only work on int/byte/long values
    switch (operator.getType()) {
      case AMPERSAND: case AMPERSAND_EQUAL: case PIPE: case PIPE_EQUAL:
      case ACCENT: case ACCENT_EQUAL: case GRAVE: case DOUBLE_LESS_THAN:
      case DOUBLE_LESS_THAN_EQUAL: case DOUBLE_GREATER_THAN:
      case DOUBLE_GREATER_THAN_EQUAL: case TRIPLE_GREATER_THAN:
      case TRIPLE_GREATER_THAN_EQUAL: {
        if (!type1.is(BYTE,INT,LONG,ANY)) {
          throw new CompileError("Left-hand operand for '" + operator.getChars() + "' must be int, byte, or long", operator);
        }
        if (!type2.is(BYTE,INT,LONG,ANY)) {
          throw new CompileError("Right-hand operand for '" + operator.getChars() + "' must be int, byte, or long", operator);
        }
        if (operator.getType().isBitShift()) { return type1;  }  // Result of bit shift is always type on lhs
        if (type1.is(ANY) || type2.is(ANY))  { return ANY;    }
        return type1.is(LONG) || type2.is(LONG) ? LONG :
               type1.is(INT)  || type2.is(INT)  ? INT :
               BYTE;
      }
    }

    if (type1.is(type2) && !type1.is(BYTE)) { return type1.unboxed(); }
    if (type1.is(ANY) || type2.is(ANY))     { return ANY;             }

    JactlType result = resultType(type1, type2);
    if (result == null) {
      throw new CompileError("Arguments of type " + type1 + " and " + type2 + " not supported by operator '" + operator.getChars() + "'", operator);
    }
    return result;
  }

  private static JactlType resultType(JactlType type1, JactlType type2) {
    if (type1.is(BYTE) && type2.is(BYTE)) {
      return BYTE;
    }
    if (type1.equals(type2)) {
      return type1;
    }
    if (type1.is(STRING) || type2.is(STRING)) {
      return ANY;
    }
    return resultMap.get(new TypePair(type1.getDelegate().unboxed(), type2.getDelegate().unboxed()));
  }

  public static JactlType commonSuperType(JactlType type1, JactlType type2) {
    if (type1 == null)                                                  { return type2;  }
    if (type2 == null)                                                  { return type1;  }

    JactlType result = _commonSuperType(type1.unboxed(), type2.unboxed());
    if (type1.isBoxed() || type2.isBoxed()) {
      result = result.boxed();
    }
    return result;
  }
  
  private static JactlType _commonSuperType(JactlType type1, JactlType type2) {
    if (type1.equals(type2))                                            { return type1;  }
    if (type1.is(CLASS) && type2.is(CLASS))                             { return CLASS;  }
    if (type1.is(CLASS) || type2.is(CLASS))                             { return ANY;    }
    if (type1.is(INSTANCE) || type2.is(INSTANCE)) {
      if (!type1.is(INSTANCE) || !type2.is(INSTANCE))                   { return ANY;   }
      ClassDescriptor classDesc2 = type2.getClassDescriptor();
      for (ClassDescriptor base = type1.getClassDescriptor(); base != null; base = base.getBaseClass()) {
        if (base.isAssignableFrom(classDesc2)) {
          return base == type1.getClassDescriptor() ? type1 : base.getClassType().createInstanceType();
        }
      }
    }
    if (type1.is(ARRAY) || type2.is(ARRAY)) {
      if (!type1.is(ARRAY) || !type2.is(ARRAY)) { return ANY; }
      return type1.getArrayElemType().equals(type2.getArrayElemType()) ? type1 : ANY;
    }
    if (type1.isNumeric() && type2.isNumeric()) {
      if (type1.is(BYTE))   { return type2; }
      if (type2.is(BYTE))   { return type1; }
      if (type1.is(INT))    { return type2; }
      if (type2.is(INT))    { return type1; }
      if (type1.is(LONG))   { return type2; }
      if (type2.is(LONG))   { return type1; }
      if (type1.is(DOUBLE)) { return type2; }
      if (type2.is(DOUBLE)) { return type1; }
      return DECIMAL;
    }
    return ANY;
  }

  /**
   * Check if type is compatible and can be converted to given type for assignment/casting etc
   * @param otherType  the type to be converted to
   * @return true if convertible
   */
  public boolean isCastableTo(JactlType otherType) {
    return isConvertibleTo(otherType, true);
  }

  /**
   * Check that a type can be converted (via coercion) to another type
   * @param otherType  the type to convert to
   * @return true if types are convertible
   */
  public boolean isConvertibleTo(JactlType otherType) {
    return isConvertibleTo(otherType, false);
  }

  /**
   * Check if type is compatible and can be converted to given type
   * Parameter isCast controls whether only strict assignment/cast conversion allowed
   * or whether more general "as" coercion allowed.
   * <p>NOTE: For instance type checks, stricter testing is done during the compile phase 
   * to detect whether the instance types are compatible. Here we just check if there is
   * an obvious discrepancy.</p>
   * @param otherType  the type to be converted to
   * @param isCast     true if looking for strict conversion
   * @return true if convertible
   */
  public boolean isConvertibleTo(JactlType otherType, boolean isCast) {
    return isConvertibleTo(otherType, isCast, false);
  }
  
  private boolean isConvertibleTo(JactlType otherType, boolean isCast, boolean isArrayElem) {
    if (otherType.isBoxedOrUnboxed(BOOLEAN))                                    { return true; }
    if (this == otherType)                                                      { return true;}
    if (!isCast) {
      // Even if not normally convertible, when using "as" we support these conversions:
      //  - Anything can be converted to STRING or BOOLEAN
      //  - String can be converted to any numeric
      //  - String can be converted to List (of chars)
      //  - Map/List can be converted to Map/List
      //  - Map can be converted to INSTANCE
      //  - INSTANCE can be converted to Map
      if (otherType.is(STRING))                                                 { return true; }
      if (is(STRING) && otherType.isNumeric())                                  { return true; }
      if (is(STRING) && otherType.is(LIST))                                     { return true; }
      if (is(MAP, LIST, ITERATOR) && otherType.is(MAP, LIST))                   { return true; }
      if (is(MAP, INSTANCE) && otherType.is(MAP, INSTANCE))                     { return true; }
      if (is(MAP, INSTANCE) && otherType.is(MAP, INSTANCE))                     { return true; }
    }
    // Allow conversion between Strings and byte[]
    if (is(STRING) && otherType.is(ARRAY) && otherType.arrayType.is(BYTE))      { return true; }
    if (is(ARRAY) && arrayType.is(BYTE) && otherType.is(STRING))                { return true; }

    if (this.type == TypeEnum.INSTANCE && otherType.type == TypeEnum.INSTANCE)  { return otherType.isAssignableFrom(this); }
    if (is(CLASS) || otherType.is(CLASS))                                       { return false; }
    if (is(ANY) || otherType.is(ANY)) {
      if (!isArrayElem)                                                         { return true; }
      if (is(ANY) && otherType.isRef())                                         { return true; }
      if (isRef() && otherType.is(ANY))                                         { return true; }
    }
    if (isNumeric() && otherType.isNumeric())                                   { return true; }
    if (is(MAP) && otherType.isJactlClass())                                    { return true; }
    if (isJactlClass() && otherType.is(MAP))                                    { return true; }
    if (is(ARRAY) && otherType.is(ARRAY)) {
      JactlType elemType = getArrayElemType();
      JactlType otherElemType = otherType.getArrayElemType();
      if (otherElemType.is(ANY) && elemType.isRef())                            { return true; }
      if (isCast && (elemType.isPrimitive() || otherElemType.isPrimitive()))    {return elemType.equals(otherElemType); }
      return elemType.isConvertibleTo(otherElemType, isCast, true);
    }
    if (is(LIST,ITERATOR,ARRAY) && otherType.is(LIST,ITERATOR,ARRAY))           { return true; }
    if (isBoxedOrUnboxed(otherType))                                            { return true; }
    if (is(STRING) && otherType.is(INT,LONG,BYTE) && !isArrayElem)              { return true; }  // for single chars --> ascii of char
    if (isHostClass() || otherType.isHostClass()) {
      Class cls = classFromType();
      Class oclss = otherType.classFromType();
      return oclss.isAssignableFrom(cls);
    }
    return false;
  }

  public boolean isAssignableFrom(JactlType otherType) {
    if (this.type == TypeEnum.INSTANCE && otherType.type == TypeEnum.INSTANCE) {
      if (isHostClass && otherType.isHostClass) {
        return getJavaClass() == otherType.getJavaClass() ||
               getJavaClass().isAssignableFrom(otherType.getJavaClass());
      }
      if (isHostClass || otherType.isHostClass) {
        return false;
      }
      if (getClassDescriptor() == null) { 
        throw new IllegalStateException("Internal error: classDescriptor should be set"); 
      }
      if (otherType.getClassDescriptor() == null) { throw new IllegalStateException("Internal error: classDescriptor should be set"); }
      return this.getClassDescriptor().isAssignableFrom(otherType.getClassDescriptor());
    }
    if (this.is(NUMBER) && otherType.isNumeric()) {
      return true;
    }
    return false;
  }

  public String descriptor() {
    switch (this.type) {
      case BOOLEAN:        return isBoxed() ? Utils.BOOLEAN_BOXED_TYPE_DESCRIPTOR : Utils.BOOLEAN_TYPE_DESCRIPTOR;
      case BYTE:           return isBoxed() ? Utils.BYTE_BOXED_TYPE_DESCRIPTOR : Utils.BYTE_TYPE_DESCRIPTOR;
      case CHAR:           return isBoxed() ? Utils.CHAR_BOXED_TYPE_DESCRIPTOR : Utils.CHAR_TYPE_DESCRIPTOR;
      case SHORT:          return isBoxed() ? Utils.SHORT_BOXED_TYPE_DESCRIPTOR : Utils.SHORT_TYPE_DESCRIPTOR;
      case INT:            return isBoxed() ? Utils.INT_BOXED_TYPE_DESCRIPTOR : Utils.INT_TYPE_DESCRIPTOR;
      case LONG:           return isBoxed() ? Utils.LONG_BOXED_TYPE_DESCRIPTOR : Utils.LONG_TYPE_DESCRIPTOR;
      case FLOAT:          return isBoxed() ? Utils.FLOAT_BOXED_TYPE_DESCRIPTOR : Utils.FLOAT_TYPE_DESCRIPTOR;
      case DOUBLE:         return isBoxed() ? Utils.DOUBLE_BOXED_TYPE_DESCRIPTOR : Utils.DOUBLE_TYPE_DESCRIPTOR;
      case DECIMAL:        return Utils.DECIMAL_TYPE_DESCRIPTOR;
      case STRING:         return Utils.STRING_TYPE_DESCRIPTOR;
      case MAP:            return Utils.MAP_TYPE_DESCRIPTOR;
      case LIST:           return Utils.LIST_TYPE_DESCRIPTOR;
      case INSTANCE:       return "L" + getInternalName() + ";";
      case CLASS:          return "L" + getInternalName() + ";";
      case ANY:            return Utils.OBJECT_TYPE_DESCRIPTOR;
      case FUNCTION:       return JactlMethodHandle.TYPE_DESCRIPTOR;
      case HEAPLOCAL:      return Utils.HEAP_LOCAL_TYPE_DESCRIPTOR;
      case ITERATOR:       return Utils.JACTL_ITERATOR_TYPE_DESCRIPTOR;
      case MATCHER:        return Utils.REGEX_MATCHER_TYPE_DESCRIPTOR;
      case CONTINUATION:   return Utils.CONTINUATION_TYPE_DESCRIPTOR;
      case ARRAY:          return "[" + arrayType.descriptor();
      default:             throw new IllegalStateException("Internal error: unexpected type " + this.type);
    }
  }

  public Type descriptorType() {
    switch (this.type) {
      case BOOLEAN:        return isBoxed() ? Utils.BOOLEAN_BOXED_TYPE : Utils.BOOLEAN_TYPE;
      case BYTE:           return isBoxed() ? Utils.BYTE_BOXED_TYPE : Utils.BYTE_TYPE;
      case INT:            return isBoxed() ? Utils.INT_BOXED_TYPE : Utils.INT_TYPE;
      case LONG:           return isBoxed() ? Utils.LONG_BOXED_TYPE : Utils.LONG_TYPE;
      case DOUBLE:         return isBoxed() ? Utils.DOUBLE_BOXED_TYPE : Utils.DOUBLE_TYPE;
      case DECIMAL:        return Utils.DECIMAL_TYPE;
      case STRING:         return Utils.STRING_TYPE;
      case MAP:            return Utils.MAP_TYPE;
      case LIST:           return Utils.LIST_TYPE;
      case INSTANCE:       return classType == null ? (classType = Type.getType(descriptor())) : classType;
      case CLASS:          return classType == null ? (classType = Type.getType(descriptor())) : classType;
      case ARRAY:          return classType == null ? (classType = Type.getType(descriptor())) : classType;
      case ANY:            return Utils.OBJECT_TYPE;
      case FUNCTION:       return Utils.JACTL_METHOD_HANDLE_TYPE;
      case HEAPLOCAL:      return Utils.HEAP_LOCAL_TYPE;
      case ITERATOR:       return Utils.JACTL_ITERATOR_TYPE;
      case NUMBER:         return Utils.NUMBER_TYPE;
      case MATCHER:        return Utils.REGEX_MATCHER_TYPE;
      case CONTINUATION:   return Utils.CONTINUATION_TYPE;
      default:             throw new IllegalStateException("Internal error: unexpected type " + this.type);
    }
  }

  public String getInternalName() {
    switch (this.type) {
      case BOOLEAN:        return isBoxed() ? Utils.BOOLEAN_BOXED_INTERNAL : Utils.BOOLEAN_INTERNAL;
      case BYTE:           return isBoxed() ? Utils.BYTE_BOXED_INTERNAL    : Utils.BYTE_INTERNAL;
      case CHAR:           return isBoxed() ? Utils.CHAR_BOXED_INTERNAL    : Utils.CHAR_INTERNAL;
      case SHORT:          return isBoxed() ? Utils.SHORT_BOXED_INTERNAL   : Utils.SHORT_INTERNAL;
      case INT:            return isBoxed() ? Utils.INT_BOXED_INTERNAL     : Utils.INT_INTERNAL;
      case LONG:           return isBoxed() ? Utils.LONG_BOXED_INTERNAL    : Utils.LONG_INTERNAL;
      case FLOAT:          return isBoxed() ? Utils.FLOAT_BOXED_INTERNAL   : Utils.FLOAT_INTERNAL;
      case DOUBLE:         return isBoxed() ? Utils.DOUBLE_BOXED_INTERNAL  : Utils.DOUBLE_INTERNAL;
      case DECIMAL:        return Utils.DECIMAL_INTERNAL;
      case STRING:         return Utils.STRING_INTERNAL;
      case MAP:            return Utils.MAP_INTERNAL;
      case LIST:           return Utils.LIST_INTERNAL;
      case ANY:            return Utils.OBJECT_INTERNAL;
      case FUNCTION:       return Utils.JACTL_METHOD_HANDLE_INTERNAL;
      case HEAPLOCAL:      return Utils.HEAP_LOCAL_INTERNAL;
      case ITERATOR:       return Utils.JACTL_ITERATOR_INTERNAL;
      case NUMBER:         return Utils.NUMBER_INTERNAL;
      case MATCHER:        return Utils.REGEX_MATCHER_INTERNAL;
      case CONTINUATION:   return Utils.CONTINUATION_INTERNAL;
      case STRING_BUILDER: return Utils.STRING_BUILDER_INTERNAL;
      case ARRAY: {
        if (arrayType.is(ARRAY)) {
          return "[" + arrayType.getInternalName();
        }
        if (arrayType.isPrimitive()) {
          return "[" + arrayType.descriptor();
        }
        return "[L" + arrayType.getInternalName() + ";";
      }
      case INSTANCE:
      case CLASS:
        if (internalName != null) {
          return internalName;
        }
        if (getClassDescriptor() != null) {
          return getClassDescriptor().getInternalName();
        }
        return null;
      default:
        throw new IllegalStateException("Unexpected value: " + this);
    }
  }

  public Class classFromType() {
    switch (this.type) {
      case BOOLEAN:       return isBoxed() ? Boolean.class : boolean.class;
      case BYTE:          return isBoxed() ? Byte.class : byte.class;
      case INT:           return isBoxed() ? Integer.class : int.class;
      case LONG:          return isBoxed() ? Long.class    : long.class;
      case DOUBLE:        return isBoxed() ? Double.class  : double.class;
      case DECIMAL:       return BigDecimal.class;
      case STRING:        return String.class;
      case MAP:           return Map.class;
      case LIST:          return List.class;
      case ANY:           return Object.class;
      case FUNCTION:      return JactlMethodHandle.class;
      case HEAPLOCAL:     return HeapLocal.class;
      case ITERATOR:      return JactlIterator.class;
      case MATCHER:       return RegexMatcher.class;
      case CONTINUATION:  return Continuation.class;
      case NUMBER:        return Number.class;
      case CLASS:         return Class.class;
      case ARRAY:         return javaClass != null ? javaClass : Array.newInstance(getArrayElemType().classFromType(), 0).getClass();
      case INSTANCE:      return isHostClass() ? javaClass : JactlObject.class;
      default: throw new IllegalStateException("Internal error: unexpected type " + type);
    }
  }

  private static void checkIsNumeric(JactlType type, String leftOrRight, Token operator) {
    if (!type.isNumeric() && !type.is(ANY)) {
      throw new CompileError("Non-numeric operand for " + leftOrRight + "-hand side of '" + operator.getChars() + "': was " + type, operator);
    }
  }

  public String typeName() {
    switch (type) {
      case BOOLEAN:        return isBoxed() ? "Boolean"   : "boolean";
      case BYTE:           return isBoxed() ? "Byte"      : "byte";
      case SHORT:          return isBoxed() ? "Short"     : "short";
      case CHAR:           return isBoxed() ? "Character" : "char";
      case INT:            return isBoxed() ? "Integer"   : "int";
      case LONG:           return isBoxed() ? "Long"      : "long";
      case FLOAT:          return isBoxed() ? "Float"     : "float";
      case DOUBLE:         return isBoxed() ? "Double"    : "double";
      case DECIMAL:        return "Decimal";
      case STRING:         return "String";
      case MAP:            return "Map";
      case LIST:           return "List";
      case ANY:            return "Object";
      case FUNCTION:       return "Function";
      case HEAPLOCAL:      return "HeapLocal";
      case MATCHER:        return "Matcher";
      case ITERATOR:       return "Iterator";
      case NUMBER:         return "Number";
      case CONTINUATION:   return "Continuation";
      case INSTANCE:       return "Instance<" + getPackagedName() + ">";
      case CLASS:          return "Class<" + getPackagedName() + ">";
      case ARRAY:          return getArrayElemType().toString() + "[]";
      case OPTIONAL:       return "OPTIONAL";
      case UNKNOWN:        return "UNKNOWN";
      case STRING_BUILDER: return "StringBuilder";
    }
    throw new IllegalStateException("Internal error: unexpected type " + type);
  }

  public String getPackagedName() {
    ClassDescriptor descriptor = getClassDescriptor();
    if (descriptor == null) {
      if (javaClass != null && JactlObject.class.isAssignableFrom(javaClass)) {
        try {
          return (String) javaClass.getDeclaredField(Utils.JACTL_PRETTY_NAME_FIELD).get(null);
        }
        catch (IllegalAccessException | NoSuchFieldException e) {
          throw new IllegalStateException("Internal error: error accessing " + Utils.JACTL_PRETTY_NAME_FIELD, e);
        }
      }
      return internalName;
    }
    return descriptor.getPrettyName();
  }

  public List<Expr> getClassNameExprs() {
    return classNameExprs;
  }

  @Override public String toString() {
    return typeName();
  }

  public void setClassDescriptor(ClassDescriptor descriptor) {
    this.classDescriptor = descriptor;
    if (descriptor instanceof HostClassDescriptor) {
      isHostClass = true;
      this.javaClass = ((HostClassDescriptor)descriptor).getHostClass();
    }
    else if (descriptor != null && descriptor.isRegisteredClass()) {
      this.isRegisteredType(true);
    }
  }

  public JactlClassDescriptor getJactlClassDescriptor() {
    if (classDescriptor == null) {
      return null;
    }
    if (classDescriptor instanceof JactlClassDescriptor) {
      return (JactlClassDescriptor)classDescriptor;
    }
    if (isHostClass) {
      throw new IllegalStateException("Internal error: expected a Jactl class but was a host class");
    }
    throw new IllegalStateException("Internal error: expected a JactlClassDescriptor but was a " + classDescriptor.getClass().getName());
  }
  
  public ClassDescriptor getClassDescriptor() {
    return classDescriptor;
  }

  @Override
  public boolean equals(Object obj) {
    if (!(obj instanceof JactlType)) {
      return false;
    }
    if (obj instanceof DelegatingJactlType) {
      obj = ((DelegatingJactlType)obj).getDelegate();
    }
    JactlType other = (JactlType)obj;
    if (this.type != other.type) {
      return false;
    }
    // If one is boxed and the other isn't...
    if (this.isRef() != other.isRef()) {
      return false;
    }
    if (is(INSTANCE,CLASS)) {
      if (this.getInternalName() != null) {
        return this.getInternalName().equals(other.getInternalName());
      }
      ClassDescriptor classDesc1 = this.getClassDescriptor();
      return classDesc1 == null ? false : classDesc1.equals(other.getClassDescriptor());
    }
    if (is(ARRAY)) {
      return getArrayElemType().equals(other.getArrayElemType());
    }
    return true;
  }
  
  public static boolean couldBeJactlType(Class<?> clss) {
    if (clss.isPrimitive()) { return false; }
    for (Class<?> jClass: JACTL_VALUE_CLASSES) {
      if (clss.isAssignableFrom(jClass)) {
        return true;
      }
    }
    return false;
  }
  
  public boolean couldBeJactlType() {
    if (is(ANY,NUMBER)) { return true;  }
    if (!isHostClass()) {
      return false;
    }
    return couldBeJactlType(getJavaClass());
  }
}
