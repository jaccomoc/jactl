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
 */

#
# Template file for generating classes.
# Fields that should not be included in constructor should be given name starting
# with '@' to indicate they are an attribute. The '@' will be stripped during
# generation.
# Comments using '#' will be stripped from generated code but everything else will
# remain as is.
#
# To generate the code run the GenerateClasses.pl perl script from this directory:
#  ./GenerateClasses.pl Expr.java > ../java/jactl/Expr.java
#

package io.jactl;

import java.util.*;
import java.lang.reflect.Method;

import io.jactl.runtime.JactlClassDescriptor;
import io.jactl.runtime.SourceLocation;
import io.jactl.compiler.MethodRef;
import org.objectweb.asm.Label;
import org.objectweb.asm.Type;

import io.jactl.runtime.FunctionDescriptor;

import static io.jactl.JactlType.HEAPLOCAL;
import static io.jactl.TokenType.STAR;
import static io.jactl.TokenType.UNDERSCORE;

/**
 * Expr classes for our AST.
 */
class Expr extends JactlUserDataHolder {

  JactlType  type;
  JactlType  parentType = null;   // For use by Intellij plugin when needing to locate field within parent type
  boolean    isResolved = false;

  boolean    isConst = false;   // Whether expression consists only of constants
  Object     constValue;        // If expression is only consts then we keep the
                                // result of evaluating the expression during the
                                // resolve phase here.

  boolean    isCallee      = false; // Whether we are the callee in a call expression
  boolean    couldBeNull   = true;  // Whether result could be null
  boolean    isAsync       = false; // Whether expression contains an async call
  boolean    usesTryCatch  = false; // Whether expression uses try/catch (e.g. ?: and ?= which try/catch NullError)

  boolean    isLValue      = false; // Whether expression is field or variable in a.b.c = xxx or v = xxx 
  boolean    isInitialiser = false; // Whether expression is an initialiser for a variable/field
  
  // Flag that indicates whether result for the Expr is actually used. Most expressions
  // have their value used, for example, when nested within another expression or when
  // the expression is used as a condition for if/while/for or as assignment to a variable.
  // For some expressions (e.g. the top Expr in an expression statement) the result of the
  // expression is ignored so this flag allows us to know whether to leave the result on
  // the stack or not.
  boolean isResultUsed = true;

  boolean wasNested = false;      // Set if expression was inside parentheses.
                                  // So we can tell difference between "x = 1" and "(x) = [1]"

  // Marker interface to indicate whether MethodCompiler visitor for that element type
  // handles leaving result on stack or not (based on isResultUsed flag) or whether
  // result management needs to be done for it.
  interface ManagesResult {}
  
  public boolean emitsTryCatch() {
    return isAsync || usesTryCatch;
  }

  // Whether expression is a direct function call (and not a closure)
  public boolean isFunctionCall() {
    if (!(this instanceof Expr.Identifier)) { return false; }
    Identifier ident = (Expr.Identifier)this;
    return ident.varDecl.type.is(JactlType.FUNCTION) && ident.varDecl.funDecl != null;
  }

  // True if expression is a MapLiteral where all keys are string literals
  public boolean isConstMap() {
    return this instanceof Expr.MapLiteral && ((Expr.MapLiteral)this).literalKeyMap != null;
  }

  // True if expr is "null"
  public boolean isNull() {
    return this instanceof Expr.Literal && ((Expr.Literal)this).value.getType().is(TokenType.NULL);
  }

  // True if this is a "new X()" expression
  public boolean isNewInstance() {
    return this instanceof Expr.InvokeNew;
  }

  // True if expression is "super"
  public boolean isSuper() {
    return this instanceof Expr.Identifier && ((Expr.Identifier)this).identifier.getStringValue().equals(Utils.SUPER_VAR);
  }

  public boolean isThis() {
    return this instanceof Expr.Identifier && ((Expr.Identifier)this).identifier.getStringValue().equals(Utils.THIS_VAR);
  }

  // True if Literal or Identifier so does not require much code generation. Used in match expressions to
  // determine whether we can duplicate the code for the result when there are multiple patterns that give
  // the same result.
  public boolean isSimple() {
    return this instanceof Expr.Literal || this instanceof Expr.Identifier || this instanceof Expr.Noop;
  }

  public boolean isLiteral() {
    return this instanceof Literal || this instanceof ListLiteral || this instanceof MapLiteral;
  }

  public boolean isStar() {
    return this instanceof Expr.Identifier && ((Expr.Identifier)this).identifier.is(STAR) ||
           this instanceof Expr.Literal && ((Expr.Literal)this).value.is(STAR) ||
           this instanceof Expr.VarDecl && ((VarDecl)this).equals.is(STAR);
  }

  public boolean isTypePattern() {
    if (this instanceof Expr.TypeExpr || this instanceof Expr.ConstructorPattern || this instanceof Expr.VarDecl) {
      return true;
    }
    if (this instanceof Expr.Identifier) {
      Identifier identifier = (Identifier) this;
      if (identifier.identifier.is(UNDERSCORE) || (identifier.varDecl != null && identifier.varDecl.isBindingVar)) {
        return true;
      }
    }
    return false;
  }

  public JactlType patternType() {
    return this instanceof Expr.TypeExpr ? ((Expr.TypeExpr) this).typeVal :
           this instanceof Expr.ConstructorPattern ? ((Expr.ConstructorPattern)this).typeExpr.typeVal :
           this.type;
  }

  public boolean shouldReportLineNumber() {
    // Don't generate line numbers for expressions whose line number is not
    // necessarily the start of the expression
    return !(this instanceof Expr.Binary || this instanceof Expr.Return || this instanceof MethodCall);
  }

  ////////////////////////////////////////////////////////////////

  class Binary extends Expr {
    Expr  left;
    Token operator;
    Expr  right;
    boolean @createIfMissing = false;  // Used for field access used as lvalues
    boolean @isFieldAccess   = false;  // True if this is a field access expression where field name and type are known
    Token @originalOperator;           // When -- or ++ is turned into x = x + 1 this is the actual --/++ op
  }

  class RegexMatch extends Expr {
    Expr    string;
    Token   operator;
    Expr    pattern;
    String  modifiers;
    boolean @isSubstitute = false;
    boolean implicitItMatch;   // True if standalone /regex/ which we then implicitly match against "it"
    VarDecl @captureArrVarDecl;
  }

  class RegexSubst extends RegexMatch {
    Expr    replace;
    boolean isComplexReplacement;   // True if replacement string has embedded expressions
    { isSubstitute = true; }
  }

  /**
   * Ternary expression - only used for:
   *     cond ? trueExpr : falseExpr
   */
  class Ternary extends Expr {
    Expr  first;
    Token operator1;
    Expr  second;
    Token operator2;
    Expr  third;
  }

  class PrefixUnary extends Expr implements ManagesResult {
    Token operator;
    Expr  expr;
  }

  class PostfixUnary extends Expr implements ManagesResult {
    Expr  expr;
    Token operator;
  }

  class Cast extends Expr {
    Token       token;
    JactlType  castType;
    Expr        expr;
  }

  class Call extends Expr {
    Token      token;
    Expr       callee;
    List<Expr> args;

    boolean @validateArgsAtCompileTime; // true if we should validate args at compile time rather than at runtime

    // If we are a call to an arbitrary function/closure then it is possible that the
    // function we are calling returns an Iterator:  def f = x.map; f()
    // In this case we need to check that if the result is not immediately used as the
    // target of a chained method call (f().each()) and the result was an Iterator then
    // the result must be converted to a List.
    boolean @isMethodCallTarget;
    
    // Sometimes a function call is actually a method call to a method in a base class
    MethodCall @methodCall;
  }

  class MethodCall extends Expr {
    Token          leftParen;
    Expr           parent;
    Token          accessOperator; // Either '.' or '?.'
    String         methodName;     // Either the method name or field name that holds a MethodHandle
    SourceLocation methodNameLocation;
    Expr           methodNameExpr;  // Needed for Intellij plugin so we can attach parentType to it for "goto definition"
    List<Expr> args;

    FunctionDescriptor @methodDescriptor;
    boolean @validateArgsAtCompileTime = true;   // true if we should validate args at compile time rather than at runtime

    // True if result of method call becomes the target of the next method call. This is used so
    // that we can allow Iterators to be the result of a list.map() call which is then itself used
    // as the target of another map() call (or call that can operator on an Iterator). Otherwise
    // we need to convert the Iterator into a List since Iterators don't really exist at the Jactl
    // language level and are only used as an implementation detail for some iteration methods.
    // E.g.: x.map().map().each()
    // This means that the x.map() can return an iterator that is then used in the next .map() which
    // returns another iterator that is used in the .each() call.
    // If the result is not to be used by another method then we convert the Iterator into a List.
    // That way x.map{} which in theory does nothing but might have side effects if the closure has
    // a side effect will still run and cause the side effects to happen even though the end result
    // is not actually used.
    boolean @isMethodCallTarget = false;
    
    boolean @forInIterator = false;  // true if used as iterator in "for (i in ...)"
    
    // For host method lookups when we have multiple choices at compile time and
    // need runtime types to select the right method
    boolean @hostClassRuntimeLookup = false;
    Method  @hostClassMethod = null;
  }

  class Literal extends Expr {
    Token   value;
    boolean @isField = false;   // True if literal uses as field name
  }

  class ListLiteral extends Expr {
    Token start;
    List<Expr> @exprs = new ArrayList<>();
  }

  class MapLiteral extends Expr {
    Token start;
    List<Pair<Expr,Expr>> @entries = new ArrayList<>();
    boolean               @isNamedArgs;    // whether this map is used as named args for function/method/constructor call
    Map<String,Expr>      @literalKeyMap;  // Map based on key names if all keys were string literals
  }

  class Identifier extends Expr {
    Token              identifier;
    Expr.VarDecl       @varDecl;               // for variable references
    boolean            @couldBeFunctionCall = false;
    boolean            @firstTimeInPattern  = false;   // used in switch patterns to detect first use of a binding var
    boolean            @createIfMissing     = false;
    boolean            @createAsList        = false;
    public FunctionDescriptor  getFuncDescriptor() { return varDecl.funDecl.functionDescriptor; }
    public JactlUserDataHolder getDeclaration()    { return varDecl == null ? null : varDecl.originalVarDecl == null ? varDecl : varDecl.originalVarDecl; }
  }

  class ClassPath extends Expr {
    Token    pkg;
    Token    className;
    Class    @hostClass;
    public String fullClassName() { return pkg.getStringValue() + "." + className.getStringValue(); }
  }

  class ExprString extends Expr {
    Token exprStringStart;
    List<Expr> @exprList = new ArrayList<>();
  }

  /**
   * Variable declaration with optional initialiser.
   * This is done as an expression in case value of the assignment
   * is returned implicitly from a function/closure.
   */
  class VarDecl extends Expr implements ManagesResult {
    Token           name;
    Token           equals;
    Expr            initialiser;
    Expr.FunDecl    @owner;               // Which function variable belongs to (for local vars)
    boolean         @isGlobal;            // Whether global (bindings var) or local
    boolean         @isHeapLocal;         // Is this a heap local var
    boolean         @isPassedAsHeapLocal; // If we are an explicit parameter and HeapLocal is passed to us from wrapper
    boolean         @isParam;             // True if variable is a parameter of function (explicit or implicit)
    boolean         @isExplicitParam;     // True if explicit declared parameter of function
    boolean         @isField;             // True if instance field of a class
    boolean         @isConstVar;          // True if declared as a constant
    boolean         @isFinal;             // True if declared as a "final" variable
    boolean         @isBindingVar;        // True if this is a binding variable in a switch destructing pattern
    int             @slot = -1;           // Which local variable slot
    int             @nestingLevel;        // What level of nested function owns this variable (1 is top level)
    Label           @declLabel;           // Where variable comes into scope (for debugger)
    Expr.FunDecl    @funDecl;             // If type is FUNCTION then this is the function declaration
    JactlClassDescriptor @classDescriptor;     // If type is CLASS then this is the class descriptor
    VarDecl         @parentVarDecl;       // If this is a HeapLocal parameter then this is the VarDecl from parent
    VarDecl         @originalVarDecl;     // VarDecl for actual original variable declaration

    // If never reassigned we know it is effectively final. This means that if we have "def f = { ... }" and
    // closure is not async and f is never reassigned (isFinal == true) we know that calls to "f()" will never
    // be async.
    boolean      @isEffectivelyFinal = true;

    
    JactlType    @lastAssignedType;      // Track last type assigned for completions in Intellij plugin

    // When we are in the wrapper function we create a variable for every parameter.
    // This points to the parameter so we can turn it into HeapLocal if necessary and
    // to set its type (if it was declared as "var") once we know the type of the initialiser.
    VarDecl      @paramVarDecl;

    Type descriptorType() { return isPassedAsHeapLocal ? HEAPLOCAL.descriptorType() : type.descriptorType(); }
  }

  /**
   * Function declaration
   * We make this an expression so we can have last statement in a block be a function declaration
   * and have it then returned as the return value of the function.
   */
  class FunDecl extends Expr implements ManagesResult {
    Token              startToken;   // Either identifier for function decl or start brace for closure
    Token              nameToken;    // Null for closures and script main
    JactlType         returnType;
    List<Stmt.VarDecl> parameters;
    Stmt.Block         @block;

    FunctionDescriptor @functionDescriptor;
    Expr.VarDecl       @varDecl;            // For the variable that we will create to hold our MethodHandle
    Expr.FunDecl       @owner;              // If we are nested inside another function then this the enclosing function

    boolean            @isWrapper;   // Whether this is the wrapper function or the real one
    Expr.FunDecl       @wrapper;     // The wrapper method that handles var arg and named arg invocations

    boolean        @isScriptMain = false; // Whether this is the funDecl for the script main function
    Stmt.ClassDecl @classDecl = null;     // For init methods this is our ClassDecl
    int            @closureCount = 0;
    boolean        @isCompiled = false;

    // Nested while loops. Used by Resolver to find target of break/continue stmts.
    Deque<Stmt.While> @whileLoops = new ArrayDeque<>();

    // Stack of blocks used during Resolver phase to track variables and which scope they
    // are declared in and used during Parser phase to track function declarations so we
    // can handle forward references during Resolver phase
    Deque<Stmt.Block> @blocks = new ArrayDeque<>();

    // Which heap locals from our parent we need passed in to us
    LinkedHashMap<String,Expr.VarDecl>       @heapLocalsByName = new LinkedHashMap<>();
    LinkedHashMap<Expr.VarDecl,Expr.VarDecl> @heapLocals       = new LinkedHashMap<>();

    HashMap<String,Expr.VarDecl> @globals = new HashMap<>();   // global vars accessed by this function

    // Remember earliest (in the code) forward reference to us so we can make sure that
    // no variables we close over are declared after that reference
    Token @earliestForwardReference;

    public boolean isClosure()    { return nameToken == null; }
    public boolean isStatic()     { return functionDescriptor.isStaticImplementation; }
    public boolean isInitMethod() { return functionDescriptor.isInitMethod; }
    public int     globalsVar()   { return isScriptMain ? (functionDescriptor.isAsync() ? 2 : 1) : -1; }
  }

  /**
   * When variable used as lvalue in an assignment
   */
  class VarAssign extends Expr implements ManagesResult {
    Identifier identifierExpr;
    Token      operator;
    Expr       expr;
  }

  /**
   * When variable used as lvalue in an assignment of type +=, -=, ...
   */
  class VarOpAssign extends Expr implements ManagesResult {
    Identifier identifierExpr;
    Token      operator;
    Expr       expr;
  }

  /**
   * Used to represent assignment to a field or list element
   */
  class FieldAssign extends Expr implements ManagesResult {
    Expr  parent;
    Token accessType;
    Expr  field;
    Token assignmentOperator;
    Expr  expr;
    JactlType @fieldType;
  }

  /**
   * Used to represent assignment to a field or list element where assignment is done with
   * one of the +=, -=, *=, ... operations
   */
  class FieldOpAssign extends Expr implements ManagesResult {
    Expr  parent;
    Token accessType;
    Expr  field;
    Token assignmentOperator;
    Expr  expr;

    // true if value before operation should be result - used for post inc/dec of fields
    // where we covert to a binary += or -= and then need the before value as the result
    boolean @isPreIncOrDec;
  }

  /**
   * Marker for when we need an Expr but we already have a value on the stack. This is used
   * for x += y type expressions which turn into x = _Noop_ + y where _Noop_ is used to mark
   * the place where the x value will be inserted into the binary expressions.
   */
  class Noop extends Expr {
    Token operator;
    Expr  @originalExpr;      // When Noop used to replace initialiser for parameters this points to original initialiser (used in Intellij plugin)
  }

  /**
   * Closure definition
   */
  class Closure extends Expr implements ManagesResult {
    Token        startToken;
    Expr.FunDecl funDecl;
    boolean      noParamsDefined;
    boolean      @closureIsBlock;  // True if closure turned out to just be a code block
  }

  class Return extends Expr {
    Token      returnToken;
    Expr       expr;
    JactlType returnType;      // Return type of the function we are embedded in
    FunDecl    @funDecl;
  }

  /**
   * Initialiser of iterable when we have: for (i in iterable) or for (i: iterable)
   */
  class ForLoopIterableInit extends Expr implements ManagesResult {
    Token token;
    Expr  initExpr;
  }
  
  /**
   * Initialiser of iterator for iterating over iterable.
   * Could be an actual iterator or an int if we have an array as our iterable.
   */
  class ForLoopIteratorInit extends Expr implements ManagesResult {
    Token token;
    VarDecl iterableVarDecl;
  }
  
  /**
   * Expression for returning next element when performing for (i: iterable)
   */
  class ForLoopIterNext extends Expr implements ManagesResult {
    Token token;
    VarDecl iterableVarDecl;
    VarDecl iteratorVarDecl;
  }

  /**
   * Expression for hasNext() on the iterator when performing for (i: iterable)
   */
  class ForLoopIterHasNext extends Expr implements ManagesResult {
    Token token;
    VarDecl iterableVarDecl;
    VarDecl iteratorVarDecl;
  }
  
  /**
   * Break statement
   */
  class Break extends Expr {
    Token breakToken;
    Token label;
    Stmt.While @whileLoop;
  }

  /**
   * Continue statement
   */
  class Continue extends Expr{
    Token continueToken;
    Token label;
    Stmt.While @whileLoop;
  }

  class Print extends Expr {
    Token printToken;
    Expr  expr;
    boolean newLine;    // Whether to print newline
  }

  class Die extends Expr {
    Token dieToken;
    Expr  expr;
  }

  class Eval extends Expr {
    Token evalToken;
    Expr  script;
    Expr  globals;
  }

  /**
   * Used to turn a list of statements into an expression so that we can support "do {...}":
   *   x == max or do { x++; y-- } and return x + y;
   */
  class Block extends Expr {
    Token      token;
    Stmt.Block block;
  }

  /**
   * Switch statement
   */
  class Switch extends Expr {
    Token            matchToken;
    Expr             subject;
    List<SwitchCase> cases;
    Expr             defaultCase;
    boolean          @isForStatement;  // True if we are using a switch expression to implement 'for (x in xxx)'
    VarDecl          @itVar;
    Stmt.Block       @block;     // Need a block for tracking it var
  }

  class SwitchCase extends Expr {
    List<Pair<Expr,Expr>> patterns;        // List of pairs of pattern/ifExpression
    Expr                  result;
    Expr                  switchSubject;   // Need to know type of switch expression for binding variables
    Stmt.Block            @block;          // Need a block for captured regex and destructured vars
  }

  /**
   * For use in constructor pattern.
   * Can be named or not:
   *   X(1,2,[_,_,a])
   *   X(i:1,j:2,list:[_,_,a])
   */
  class ConstructorPattern extends Expr {
    Token      token;
    TypeExpr   typeExpr;
    Expr       args;
  }

  /**
   * Expr for wrapping a type. Used for instanceof, !instanceof, and as
   */
  class TypeExpr extends Expr {
    Token      token;
    JactlType typeVal;
  }

  /**
   * Comma-separated list of expressions in parentheses.
   * Used for multi-assignments: (x,y,z) = [1,2,3]
   * Only used within Parser at the moment (unless we eventually support comma as an operator)
   */
  class ExprList extends Expr {
    Token      token;
    List<Expr> exprs;
  }

  ////////////////////////////////////////////////////////////////////

  // = Used when generating wrapper method

  /**
   * Array length
   */
  class ArrayLength extends Expr implements ManagesResult {
    Token token;
    Expr array;
  }

  /**
   * Array get
   */
  class ArrayGet extends Expr implements ManagesResult {
    Token token;
    Expr  array;
    Expr  index;
  }

  /**
   * LoadParamValue - load value needed for a param.
   * Can be HeapLocal if isPassedAsHeapLocal is set or just a standard value.
   */
  class LoadParamValue extends Expr implements ManagesResult {
    Token name;
    Expr.VarDecl paramDecl;
    Expr.VarDecl @varDecl;
  }

  /**
   * Invoke a user function - used for invoking actual function at end of varargs wrapper function
   */
  class InvokeFunDecl extends Expr implements ManagesResult {
    Token        token;
    Expr.FunDecl funDecl;
    List<Expr>   args;
  }

  /**
   * Invoke init method of a class
   */
  class InvokeInit extends Expr {
    Token            token;
    // Whether to use INVOKESPECIAL or INVOKEVIRTUAL. INVOKESPECIAL needed when invoking super.method().
    boolean          invokeSpecial;
    JactlClassDescriptor  classDescriptor;
    List<Expr>       args;
  }

  /**
   * Invoke an internal utility function
   */
  class InvokeUtility extends Expr {
    Token       token;
    MethodRef   method;
    List<Expr>  args;
  }

  /**
   * Create a new instance of a class
   */
  class InvokeNew extends Expr {
    Token      token;
    JactlType  instanceType;
    List<Expr> @dimensions = new ArrayList<>();
    List<Expr> @args;       // for invoking constructor of host class instances (where enabled)
    Token      @leftParen;   // token for where args start
    MethodCall @callInit;    // for Jactl objects the method call to _$j$init
  }

  /**
   * Load default value of given type onto stack
   */
  class DefaultValue extends Expr {
    Token      token;
    JactlType varType;
  }

  /**
   * For situations where we know the class name up front and don't want to have to create
   * a new JactlType value for it.
   */
  class InstanceOf extends Expr {
    Token  token;
    Expr   expr;      // The object for which we are checking the type
    String className; // The internal class name to check for
  }

  /**
   * Cast to given type
   */
  class CheckCast extends Expr {
    Token      token;
    Expr       expr;      // Object being cast
    JactlType castType;  // Type to cast to
  }

  /**
   * Used in init method to convert an expression into a user instance type. If the expression
   * is not the right type but is a Map/List we invoke the constructor to convert into the right
   * instance type.
   */
  class ConvertTo extends Expr {
    Token      token;
    JactlType varType;
    Expr       expr;
    Expr       source;
    Expr       offset;
  }

  /**
   * Used for times when we need to get the source or offset value from our params (when needsLocation is set).
   * Since we don't declare formal parameters for these we use this as a special place holder.
   */
  class SpecialVar extends Expr {
    Token   name;          // $source or $offset (Utils.SOURCE_VAR_NAME, Utils.OFFSET_VAR_NAME)
    FunDecl @function;     // Our current function
  }

  /**
   * Cast existing stack value (used in Match expression to convert results to the right type)
   */
  class StackCast extends Expr {
    Token     token;
    JactlType castType;
  }
}
