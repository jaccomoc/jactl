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

import io.jactl.runtime.RuntimeUtils;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.jactl.JactlName.NameType.FILE;
import static io.jactl.JactlType.*;
import static io.jactl.TokenType.*;
import static io.jactl.TokenType.BOOLEAN;
import static io.jactl.TokenType.BYTE;
import static io.jactl.TokenType.CLASS;
import static io.jactl.TokenType.DECIMAL;
import static io.jactl.TokenType.DOUBLE;
import static io.jactl.TokenType.INT;
import static io.jactl.TokenType.LIST;
import static io.jactl.TokenType.LONG;
import static io.jactl.TokenType.MAP;
import static io.jactl.TokenType.STRING;

/**
 * Recursive descent parser for parsing the Jactl language.
 * In general, we try to avoid too much lookahead in the parsing to make the parsing efficient
 * but there are a couple of places where lookahead is required to disambiguate parts of the
 * grammar.
 * Usually a single token lookahead suffices, but we support arbitrary amounts of lookahead.
 * <p>
 * After the parsing has been done and the AST generated, the resulting AST needs to be passed
 * to the Resolver which resolves all variable references and does as much validation as possible
 * to validate types of operands in expressions.
 * </p><p>
 * Finally, the Compiler then should be invoked to compile the AST into JVM byte code.
 * </p>
 * To extract the EBNF grammar from the comments grep out lines starting with '  *#'
 */
public class Parser {
  BuilderImpl           tokeniser;
  List<CompileError>    errors       = new ArrayList<>();
  Deque<Stmt.ClassDecl> classes      = new ArrayDeque<>();
  boolean               ignoreEol    = false;   // Whether EOL should be treated as whitespace or not
  String                packageName;
  Token                 packageToken;
  JactlContext          context;
  int                   uniqueVarCnt = 0;

  // Whether we are currently doing a lookahead in which case we don't bother keeping
  // track of state such as functions declared per block and nested functions.
  // We increment every time we start a lookahead (which can then do another lookahead)
  // and decrement when we finish. If value is 0 then we are not in a lookahead.
  int lookaheadCount = 0;

  public Parser(Tokeniser tokeniser, JactlContext context, String packageName) {
    this(new BuilderImpl(tokeniser), context, packageName);
  }

  public Parser(BuilderImpl tokeniser, JactlContext context, String packageName) {
    this.tokeniser = tokeniser;
    this.context = context;
    this.packageName = packageName;
  }

  /**
   * <pre>
   * # parseScript ::= packageDecl? importStmt* script
   * </pre>
   *
   * @param scriptClassName the class name to use for the script
   * @return the ClassDecl for the compiled script
   */
  public Stmt.ClassDecl parseScript(String scriptClassName) {
//    Marker mark = tokeniser.mark();
    packageDecl();
    List<Stmt.Import> importStmts = importStmts();
    Token             start       = peek();
    Stmt.ClassDecl    scriptClass = new Stmt.ClassDecl(start.newIdent(scriptClassName), packageName, packageToken, null, null, false);
    scriptClass.imports = importStmts;
    pushClass(scriptClass);
    try {
      scriptClass.scriptMain = script();
//      mark.done(scriptClass);
      return scriptClass;
    } finally {
      popClass();
      tokeniser.done();
    }
  }

  /**
   * Parse a Jactl file. If it contains a single class declaration then treat it as a class, otherwise parse it as a
   * script.
   *
   * @param scriptName name to use for Script class name if we are parsing a script
   * @return the Stmt.ClassDecl for the class or script as appropriate
   */
  public Stmt.ClassDecl parseScriptOrClass(String scriptName) {
    Marker fileMark = tokeniser.mark();
    Token  start   = tokeniser.peek();
    Stmt firstStmt = null;
    try {
      Stmt.ClassDecl script = parseScript(scriptName);
      List<Stmt>     stmts  = script.scriptMain.declExpr.block.stmts.stmts;
      // Use stmt at index 1 since stmt at index 0 will be declaration for _j$globals
      if (stmts.size() == 2 && stmts.get(1) instanceof Stmt.ClassDecl) {
        Stmt.ClassDecl classDecl = (Stmt.ClassDecl) stmts.get(1);
        classDecl.imports = script.imports;
        firstStmt = classDecl;
        return classDecl;
      }
      firstStmt = stmts.get(0);
      return script;
    }
    finally {
      fileMark.done(new JactlName(start, FILE, firstStmt));
    }
  }

  private boolean isNotBeginEndBlock(Stmt stmt) {
    boolean isBeginEndBlock = stmt instanceof Stmt.Block && (((Stmt.Block) stmt).isBeginBlock || ((Stmt.Block) stmt).isEndBlock);
    return !isBeginEndBlock;
  }

  /**
   * <pre>
   * # parseClass ::= packageDecl? importStmt* classDecl EOF
   * </pre>
   *
   * @return the ClassDecl for the class
   */
  public Stmt.ClassDecl parseClass() {
    Marker mark = tokeniser.mark();
    packageDecl();
    List<Stmt.Import> importStmts = importStmts();
    Stmt.ClassDecl    classDecl   = classDecl();
    classDecl.imports = importStmts;
    matchAnyIgnoreEOL(SEMICOLON);
    expect(EOF);
    mark.done(classDecl);
    tokeniser.done();
    return classDecl;
  }

  ////////////////////////////////////////////

  // = Stmt

  public static final TokenType[] simpleTypes  = new TokenType[]{BOOLEAN, BYTE, INT, LONG, DOUBLE, DECIMAL, STRING};
  public static final TokenType[] builtinTypes = Stream.concat(Arrays.stream(simpleTypes), Stream.of(DEF, OBJECT, MAP, LIST)).toArray(TokenType[]::new);
  public static final TokenType[] typesAndVar  = Stream.concat(Arrays.stream(builtinTypes), Stream.of(VAR)).toArray(TokenType[]::new);

  /**
   * <pre>
   * # script ::= block
   * </pre>
   */
  private Stmt.FunDecl script() {
    Token start = peek();
    if (start.is(EOL)) {
      advance();
      start = peek();
    }
    Token scriptName = start.newIdent(Utils.JACTL_SCRIPT_MAIN);
    // Scripts take a single parameter which is a Map of globals
    Stmt.VarDecl   globalsParam = Utils.createParam(start.newIdent(Utils.JACTL_GLOBALS_NAME).setGenerateLineNumber(false), JactlType.MAP);
    Stmt.FunDecl   funDecl      = parseFunDecl(scriptName, false, scriptName, ANY, Utils.listOf(globalsParam), EOF, true, false, false);
    expectOrNull(true, EOF);
    Stmt.ClassDecl scriptClass  = classes.peek();
    scriptClass.scriptMain = funDecl;
    List<Stmt> scriptStmts = scriptClass.scriptMain.declExpr.block.stmts.stmts;
    scriptClass.innerClasses = scriptStmts.stream()
                                          .filter(stmt -> stmt instanceof Stmt.ClassDecl)
                                          .map(stmt -> (Stmt.ClassDecl) stmt)
                                          .collect(Collectors.toList());
    // Find all BEGIN blocks and move to start and END blocks and move to the end
    List<Stmt> beginBlocks = scriptStmts.stream()
                                        .filter(stmt -> stmt instanceof Stmt.Block)
                                        .filter(stmt -> ((Stmt.Block) stmt).isBeginBlock)
                                        .collect(Collectors.toList());
    List<Stmt> endBlocks = scriptStmts.stream()
                                      .filter(stmt -> stmt instanceof Stmt.Block)
                                      .filter(stmt -> ((Stmt.Block) stmt).isEndBlock)
                                      .collect(Collectors.toList());

    // If we have begin/end blocks or have to wrap script in a while loop for reading from input
    if (!beginBlocks.isEmpty() || !endBlocks.isEmpty() || context.printLoop() || context.nonPrintLoop()) {
      Stream<Stmt> bodyStream = scriptStmts.stream().filter(this::isNotBeginEndBlock).filter(stmt -> stmt != globalsParam);
      if (context.nonPrintLoop() || context.printLoop()) {
        List<Stmt> body       = bodyStream.collect(Collectors.toList());
        Token      whileToken = !body.isEmpty() ? body.get(0).location : start;
        // : while ((it = nextLine()) != null)
        Stmt.While whileStmt = new Stmt.While(whileToken,
                                              new Expr.Binary(
                                                new Expr.VarAssign(new Expr.Identifier(whileToken.newIdent(Utils.IT_VAR)),
                                                                   new Token(EQUAL, whileToken),
                                                                   new Expr.Call(whileToken,
                                                                                 new Expr.Identifier(whileToken.newIdent("nextLine")),
                                                                                 Utils.listOf())),
                                                new Token(BANG_EQUAL, whileToken),
                                                new Expr.Literal(new Token(NULL, whileToken).setValue(null))), null);
        if (context.printLoop()) {
          Expr.Print println = new Expr.Print(whileToken, new Expr.Identifier(whileToken.newIdent(Utils.IT_VAR)), true);
          println.isResultUsed = false;
          body.add(new Stmt.ExprStmt(whileToken, println));
        }
        Stmt.Stmts whileBody = new Stmt.Stmts(whileToken);
        whileBody.stmts = body;
        whileStmt.body = whileBody;
        bodyStream = Stream.of(whileStmt);
      }

      scriptClass.scriptMain.declExpr.block.stmts.stmts =
        Stream.of(Stream.of(globalsParam),
                  beginBlocks.stream(),
                  bodyStream,
                  endBlocks.stream())
              .flatMap(s -> s)
              .collect(Collectors.toList());
    }
    return funDecl;
  }

  /**
   * <pre>
   * # packageDecl ::= PACKAGE packageName
   * </pre>
   */
  private void packageDecl() {
    matchAny(EOL);
    Marker mark = tokeniser.markForRollback();
    try {
      if (matchAny(PACKAGE)) {
        Token packagePathToken = peek();
        List<String> packagePath = packageName();
        matchAnyIgnoreEOL(SEMICOLON);
        String pkg = String.join(".", packagePath);
        if (packageName != null && !packageName.isEmpty() && !pkg.equals(packageName)) {
          error("Declared package name of '" + pkg + "' conflicts with package name '" + packageName + "'", packagePathToken, false);
        }
        packageName = pkg;
        mark.done(new JactlName(packagePathToken, JactlName.NameType.PACKAGE));
        mark = null;
      }
      if (packageName == null) {
        error("Package name not declared or otherwise supplied", peek(), false);
      }
      else {
        if (mark != null) {
          mark.rollback();
        }
      }
    }
    catch (CompileError error) {
      markError(mark, error);
    }
  }

  /**
   * #  packageName ::= IDENTIFIER (DOT IDENTIFIER) *
   */
  private List<String> packageName() {
    List<String> packagePath = new ArrayList<>();
    do {
      packagePath.add(expect(IDENTIFIER).getStringValue());
    } while (matchAny(DOT));
    return packagePath;
  }

  /**
   * # importStmts ::= importStmt *
   */
  List<Stmt.Import> importStmts() {
    List<Stmt.Import> stmts = new ArrayList<>();
    matchAny(EOL);
    while (peek().is(IMPORT)) {
      try {
        stmts.add(marked(true, this::importStmt, EOL, SEMICOLON));
      }
      catch (CompileError ignore) {
      }
      matchAny(EOL);
    }
    return stmts;
  }

  private static final TokenType[] IDENTIFIER_OR_UPPERCASE_TOKEN = Stream.concat(Stream.of(IDENTIFIER), Stream.of(TOKENS_WITH_UPPERCASE)).toArray(TokenType[]::new);
  private static final TokenType[] IDENTIFIER_STAR_AND_UPPERCASE = Stream.concat(Stream.of(IDENTIFIER,STAR), Stream.of(TOKENS_WITH_UPPERCASE)).toArray(TokenType[]::new);

                                                                                                             /**
   * # importStmt ::= IMPORT classPath (AS IDENTIFIER)?
   * #              | IMPORT classPath DOT STAR
   * #              | IMPORT packageName DOT STAR
   * #              | IMPORT STATIC classPath DOT ( IDENTIFIER | STAR )
   */
  private Stmt.Import importStmt() {
    Token      importToken = advance();
    boolean    isStatic    = matchAny(STATIC);
    List<Expr> className   = new ArrayList<>(Utils.listOf(classPathOrIdentifier(false)));
    boolean    isClassPath = className.size() == 1 && className.get(0) instanceof Expr.ClassPath;
    int        starCount   = 0;
    while (matchAny(DOT)) {
      if (starCount > 0) {
        error("Unexpected token '.' after '*'", previous(), false);
      }
      // Can't have '*' after a class path unless a static import
      Expr.Identifier identifier = isClassPath && !isStatic ? marked(true, () -> context.allowHostAccess ? identifier(IDENTIFIER_OR_UPPERCASE_TOKEN) : identifier(IDENTIFIER))
                                                            : marked(true, () -> context.allowHostAccess ? identifier(IDENTIFIER_STAR_AND_UPPERCASE) : identifier(IDENTIFIER,STAR));
      if (identifier.identifier.is(STAR)) {
        starCount++;
      }
      className.add(identifier);
    }
    if (isStatic && className.size() < 2) {
      error("Expected '.' after class name", className.get(0).location, false);
    }
    Token as = starCount == 0 && matchAny(AS) ? expectOrNull(false, IDENTIFIER) : null;
    if (!isStatic && as != null && !Character.isUpperCase(as.getStringValue().charAt(0))) {
      error("Alias name for imported class must start with uppercase letter", as, false);
    }
    expectOrNull(false, EOF, EOL, SEMICOLON);
    if (!isClassPath && starCount == 0) {
      // Check that initial segment looks like a class name (starts with uppercase char)
      if (!Utils.isValidClassName(((Expr.Identifier)className.get(0)).identifier.getStringValue())) {
        error("Expecting class name or valid package", className.get(0).location);
      }
    }
    return new Stmt.Import(importToken, className, as, isStatic);
  }

  /**
   * <pre>
   *# block ::= LEFT_BRACE stmts RIGHT_BRACE
   *#         | stmts EOF      // Special case for top most script block
   *#
   * </pre>
   */
  private Stmt.Block block(boolean isDollarBrace) {
    return marked(true, isDollarBrace ? this::getDollarBraceBlock : this::getBraceBlock);
  }

  private Stmt.Block getBraceBlock() { return getBlock(false); }
  private Stmt.Block getDollarBraceBlock() { return getBlock(true); }
  
  private Stmt.Block getBlock(boolean isDollarBrace) {
    Token      openBlock = expect(isDollarBrace ? DOLLAR_BRACE : LEFT_BRACE);
    Stmt.Block block     = blockBody(openBlock, TokenType.RIGHT_BRACE, this::declaration);
    expect(TokenType.RIGHT_BRACE);
    return block;
  }

  private Stmt.Block blockBody(Token openBlock, TokenType endBlock, Supplier<Stmt> stmtSupplier) {
    boolean currentIgnoreEol = ignoreEol;
    ignoreEol = false;
    Stmt.Stmts stmts = new Stmt.Stmts(openBlock);
    Stmt.Block block = new Stmt.Block(openBlock, stmts);
    pushBlock(block);
    try {
      stmts(stmts, stmtSupplier, endBlock);
      return block;
    }
    finally {
      popBlock();
      ignoreEol = currentIgnoreEol;
    }
  }

  /**
   * <pre>
   *# stmts ::= declaration*
   * </pre>
   */
  private void stmts(Stmt.Stmts stmts, Supplier<Stmt> stmtSupplier, TokenType endBlock) {
    Stmt previousStmt = null;
    stmts.location = peek();
    while (true) {
      matchAny(EOL);     // Ignore new lines if present
      if (peek().is(EOF,endBlock)) {
        break;
      }

      try {
        Token location    = peek();
        Marker mark = tokeniser.mark();
        Stmt  declaration = stmtSupplier.get();
        if (declaration != null) {
          stmts.stmts.add(declaration);
          if (previousStmt instanceof Stmt.Return) {
            markError(mark, createError("Unreachable statement", location));
          }
          else {
            mark.drop();
          }
          previousStmt = declaration;
        }
        else {
          mark.drop();
        }
      }
      catch (CompileError e) {
        throw e;
      }
    }
  }

  /**
   * <pre>
   *# declaration ::= multiVarDecl
   *#               | funDecl
   *#               | varDecl
   *#               | classDecl
   *#               | statement
   * </pre>
   */
  private Stmt declaration() {
    return declaration(false);
  }

  private static final TokenType[] endOfDeclaration = {EOL, EOF, SEMICOLON, RIGHT_BRACE};
  private Stmt declaration(boolean inClassDecl) {
    matchAny(EOL);
    return marked(false, inClassDecl ? this::declarationInClassDecl : this::declarationNotInClassDecl, endOfDeclaration);
  }
  
  private Stmt declarationInClassDecl() {
    Stmt _decl = _declaration(true);
    if (_decl != null && !previousWas(EOL,EOF,SEMICOLON) && !peekIsEOL() && peek().isNot(EOF, SEMICOLON, RIGHT_BRACE)) {
      unexpected("Expecting end of statement");
    }
    return _decl;
  }
  
  private Stmt declarationNotInClassDecl() {
    Stmt _decl = _declaration(false);
    if (_decl != null && !previousWas(EOL,EOF,SEMICOLON) && !peekIsEOL() && peek().isNot(EOF, SEMICOLON, RIGHT_BRACE)) {
      unexpected("Expecting end of statement");
    }
    return _decl;
  }

  private Stmt _declaration(boolean inClassDecl) {
    matchAny(EOL);
    Token token = peek();
    if (token.is(CLASS)) {
      return classDecl();
    }
    if (token.is(SEMICOLON)) {
      // Empty statement
      advance();
      return null;
    }

    // Look for multi var declaration: def (x, y) = [1,2]
    //                             or: def (int x, def y) = [1,2]
    if (lookahead(DEF, LEFT_PAREN)) {
      return multiVarDecl(inClassDecl);
    }
    
    // Check for label
    boolean isLabel = token.is(IDENTIFIER) && lookahead(IDENTIFIER, COLON);
    
    // Look for function declaration: <type> <identifier> "(" ...
    boolean mightBeVarFunDecl = !isLabel && token.is(typesAndVar) || token.is(STATIC, FINAL, IDENTIFIER, CONST);
    if (mightBeVarFunDecl) {
      Stmt decl = varOrFunDecl(inClassDecl);
      if (decl != null) {
        return decl;
      }
    }
    if (inClassDecl) {
      unexpected("Expected field, method, or class declaration", false, IDENTIFIER, EOL);
    }
//    matchAny(EOL);
    return _statement();
  }

  /**
   * <pre>
   *# statement ::= ifStmt
   *#             | (IDENTIFIER COLON) ? forStmt
   *#             | (IDENTIFIER COLON) ? whileStmt
   *#             | (IDENTIFIER COLON) ? doUntilStmt
   *#             | beginEndBlock
   *#             | LEFT_BRACE stmts RIGHT_BRACE
   *#             | exprStmt
   * </pre>
   */
  private Stmt statement() {
    matchAny(EOL);
    return marked(true, this::_statement);
  }

  private Stmt _statement() {
    Stmt stmt = null;
    skipNewLines();
    switch (peek().getType()) {
      case LEFT_BRACE:        if (isMapLiteral())       stmt = exprStmt();      break;
      case BEGIN: case END:   if (isAtScriptTopLevel()) return beginEndBlock(); break;
      case IF:                return ifStmt();
      case WHILE:             return whileStmt(null);
      case FOR:               return forStmt(null);
      case DO:                stmt = doUntilStmt(null);                   break;
      case SEMICOLON:         return null;
      case IDENTIFIER:        if (lookaheadNoEOL(IDENTIFIER, COLON)) {
                                Token label = expect(IDENTIFIER);
                                expect(COLON);
                                matchAny(EOL);
                                if (peek().is(WHILE)) return whileStmt(label);
                                if (peek().is(FOR))   return forStmt(label);
                                if (peek().is(DO))    return doUntilStmt(label);
                                unexpected("Labels can only be applied to for, while, and do/until loops");
                              }
                              break;
    }

    if (stmt == null) {
      stmt = exprStmt();
    }
    if (!(stmt instanceof Stmt.ExprStmt)) {
      return stmt;
    }
    Stmt.ExprStmt exprStmt = (Stmt.ExprStmt)stmt;
    if ((ignoreEol || !previousWas(EOL)) && matchAny(IF,UNLESS)) {
      // For all other expressions we allow a following "if" or "unless" so if we have one
      // of those we will convert into an if statement
      Token ifToken = previous();
      Expr  condition = expression();
      if (ifToken.is(IF)) {
        return new Stmt.If(ifToken, condition, exprStmt, null);
      }
      else {
        return new Stmt.If(ifToken, condition, null, exprStmt);
      }
    }

    // If we have a solitary return expression then convert to return statement
    if (exprStmt.expr instanceof Expr.Return) {
      final Expr.Return returnExpr = (Expr.Return) exprStmt.expr;
      returnExpr.isResultUsed = true;
      return new Stmt.Return(returnExpr.returnToken, returnExpr);
    }
    return exprStmt;
  }

  /**
   * <pre>
   * # type ::= DEF | VAR
   * #          | ( (BOOLEAN | BYTE | INT | LONG | DOUBLE | DECIMAL | STRING | MAP | LIST | OBJECT) (LEFT_SQUARE RIGHT_SQUARE) * )
   * #          | ( className ( LEFT_SQUARE RIGHT_SQUARE ) * )
   * </pre>
   *
   * @param varAllowed       true if "var" is allowed in place of a type name
   * @param ignoreArrays     true if we should ignore "[" after the type
   * @param ignoreArrayError true if we ignore arrays for types that don't allow it
   * @param throwIfError
   */
  JactlType type(boolean varAllowed, boolean ignoreArrays, boolean ignoreArrayError, boolean throwIfError) {
    Token  location = peek();
    Marker mark     = tokeniser.mark();
    try {
      JactlType type;
      Token     typeToken = null;
      if (matchAny(varAllowed ? typesAndVar : builtinTypes)) {
        typeToken = previous();
        type = JactlType.valueOf(typeToken.getType());
      }
      else {
        List<Expr> classNm = null;
        if (peekIgnoreEOL().is(IDENTIFIER)) {
          classNm = tryOrNull(throwIfError ? this::classNameThrows : this::classNameNoThrow);
        }
        if (classNm != null) {
          type = createInstanceType(classNm, context);
        }
        else {
          if (throwIfError) {
            unexpected("Expected type", true);
          }
          type = OPTIONAL;
        }
      }
      // Allow arrays for everything but "def" and "var"
      if (!ignoreArrayError && typeToken != null && typeToken.is(VAR, DEF) && peek().is(LEFT_SQUARE)) {
        unexpected("Unexpected '[' after " + typeToken.getChars(), throwIfError);
      }
      if (type != OPTIONAL && !ignoreArrays) {
        while (matchAny(LEFT_SQUARE)) {
          type = arrayOf(type);
          expectOrSkip(RIGHT_SQUARE, true, EOL, COMMA, RIGHT_PAREN, RIGHT_BRACE, RIGHT_SQUARE);
        }
      }
      mark.done(type, location);
      return type;
    }
    catch (CompileError error){
      markError(mark, error);
      throw error;
    }
  }

  private Stmt.FunDecl _funDecl(boolean inClassDecl, boolean isStatic, JactlType returnType, Marker mark, Token start, boolean isFinal) {
    Token     name       = markName(() -> expect(IDENTIFIER), inClassDecl ? JactlName.NameType.METHOD : JactlName.NameType.FUNCTION);
    expect(LEFT_PAREN);
    matchAny(EOL);
    List<Stmt.VarDecl> parameters = parameters(RIGHT_PAREN);
    if (parameters == null) {
      parameters = Collections.emptyList();
    }
    if (inClassDecl && !isStatic && name.getStringValue().equals(Utils.TO_STRING)) {
      if (!returnType.is(JactlType.STRING, ANY)) {
        mark.error(createError(Utils.TO_STRING + "() must return String or use 'def'", start));
      }
      else
      if (!parameters.isEmpty()) {
        mark.error(createError(Utils.TO_STRING + "() cannot have parameters", parameters.get(0).name));
      }
    }
    if (!mark.isError()) {
      mark.drop();
    }
    matchAny(EOL);
    Stmt.FunDecl funDecl = parseFunDecl(start, true, name, returnType, parameters, RIGHT_BRACE, false, isStatic, isFinal);
    Utils.createVariableForFunction(funDecl);
    funDecl.declExpr.varDecl.isField = inClassDecl;
    return funDecl;
  }

  /**
   * <pre>
   *# parameters ::= ( varDecl ( COMMA varDecl ) * ) ?
   * </pre>
   */
  private List<Stmt.VarDecl> parameters(TokenType endToken) {
    assert endToken.is(ARROW,RIGHT_PAREN);
    if (endToken.is(RIGHT_PAREN)) {
      return marked(false, this::_parametersRightParen, EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE);
    }
    return tryOrNull(this::_parametersArrow);
  }
  
  private List<Stmt.VarDecl> _parametersArrow() {
    return _parameters(ARROW);
  }
  
  private List<Stmt.VarDecl> _parametersRightParen() {
    return _parameters(RIGHT_PAREN);
  }

  private List<Stmt.VarDecl> _parameters(TokenType endToken) {
    List<Stmt.VarDecl> parameters = new ArrayList<>();
    while (!peek().is(EOF,endToken)) {
      skipNewLines();
      if (!parameters.isEmpty()) {
        expect(COMMA);
        matchAny(EOL);
      }
      Stmt.VarDecl varDecl = marked(false, this::singleVarWithOptionalType);
      if (varDecl != null) {
        varDecl.declExpr.isParam = true;
        parameters.add(varDecl);
      }
      else {
        return null;
      }
      matchAny(EOL);
    }
    if (peek().is(EOF)) {
      return null;
    }
    matchAny(endToken);
    return parameters;
  }

  private Stmt.VarDecl singleVarWithOptionalType() {
    Token token = peekIgnoreEOL();
    JactlType type = optionalType();
    // Note that unlike a normal varDecl where commas separate different vars of the same type,
    // with parameters we expect a separate comma for parameter with a separate type for each one,
    // so we build up a list of singleVarDecl.
    Stmt.VarDecl varDecl = singleVarDecl(type, false, false, true, false);
    varDecl.typeToken = token;
    return varDecl;
  }

  /**
   * This is used in situations where we either have a type followed by an identifier or an identifier
   * on its own.
   * @return the type or ANY if no type specified
   */
  private JactlType optionalType() {
    Marker mark = tokeniser.mark();
    JactlType type = null;
    Token next = peek();
    if (next.is(typesAndVar)) {
      type = type(true, false, false, false);
    }
    if (type == null && !peekIgnoreEolIs(IDENTIFIER)) {
      unexpected("Expected valid type or parameter name", false, EOL, LEFT_BRACE, RIGHT_BRACE, RIGHT_PAREN);
      mark.drop();
      return ANY;
    }
    if (type == null) {
      List<Expr> classNm = tryOrNull(this::classNameNoThrow);
      type = classNm == null ? null : createInstanceType(classNm, context);
    }
    if (type == null) {
      mark.drop();
    }
    else {
      mark.done(type, next);
    }
    return type == null ? ANY : type;
  }

  /**
   *# varOrFunDecl ::= ( STATIC | FINAL | CONST )* type ( STATIC FINAL CONST )* IDENTIFIER ( LEFT_PAREN parameters? RIGHT_PAREN block ) ?
   */
  private Stmt varOrFunDecl(boolean inClassDecl) {
    Token start = peek();
    Marker mark = tokeniser.markForRollback();
    Token finalToken  = null;
    Token constToken  = null;
    Token staticToken = null;
    Token typeToken   = null;
    JactlType type = null;
    LOOP: while (true) {
      skipNewLines();
      Token token = peek();
      switch (token.getType()) {
        case CONST:
          if (constToken == null && finalToken == null && staticToken == null) {
            constToken = token;
            advance();
          }
          else {
            unexpected("cannot combine with " + combinedErr(constToken, finalToken, staticToken), false);
          }
          break;
        case STATIC:
          if (staticToken == null && finalToken == null && constToken == null) {
            staticToken = token;
            advance();
          }
          else {
            unexpected("cannot combine with " + combinedErr(constToken, finalToken, staticToken), false);
          }
          break;
        case FINAL:
          if (finalToken == null && constToken == null && staticToken == null) {
            finalToken = token;
            advance();
          }
          else {
            unexpected("cannot combine with " + combinedErr(constToken, finalToken, staticToken), false);
          }
          break;
        default:
          break LOOP;
      }
    }

    Token token = peek();
    if (token.is(typesAndVar) || (constToken == null && token.is(IDENTIFIER))) {
      typeToken = token;
      type = type(true, false, false, false);
      if (type.is(OPTIONAL)) {
        // Identifier was not a type
        mark.rollback();
        return null;
      }
      skipNewLines();
      if (token.is(IDENTIFIER) && peek().isNot(IDENTIFIER)) {
        mark.rollback();
        return null;
      }
    }
    if (constToken != null) {
      // Check for simple types
      if (type != null) {
        if (type.is(UNKNOWN,ANY)) {
          error("unexpected token '" + typeToken.getChars() + "'", typeToken);
        }
        else if (!type.is(JactlType.BOOLEAN, JactlType.BYTE, JactlType.INT, JactlType.LONG, JactlType.DOUBLE, JactlType.DECIMAL, JactlType.STRING)) {
          error("Constants can only be simple types", typeToken);
        }
      }
      else {
        // Type will be based on type of intialiser
        type = createUnknown();
      }
    }
    if (constToken == null && lookahead(IDENTIFIER, LEFT_PAREN)) {
      return _funDecl(inClassDecl, staticToken != null, type, mark, start, finalToken != null);
    }
    try {
      if (staticToken != null) {
        error("Class field cannot be static", staticToken);
      }
      return _varDecl(inClassDecl, type, constToken != null, finalToken != null);
    }
    finally {
      mark.drop();
    }
  }
  
  private static String combinedErr(Token constToken, Token finalToken, Token staticToken) {
    if (constToken != null) { return "const"; }
    if (finalToken != null) { return "final"; }
    if (staticToken != null) { return "static"; }
    throw new IllegalStateException("Internal error");
  }
  
  private Stmt _varDecl(boolean inClassDecl, JactlType type, boolean isConst, boolean isFinal) {
    Stmt.Stmts stmts     = new Stmt.Stmts(peek());
    JactlType  finalType = type;
    stmts.stmts = marked(false, () -> {
      List<Stmt> varDecls = new ArrayList<>();
      // For first variable we could be in "for (var x in [...])" so we allow no initialiser
      varDecls.add(singleVarDecl(finalType, inClassDecl, isConst, false, isFinal));
      while (matchAny(COMMA)) {
        matchAny(EOL);
        varDecls.add(this.marked(true, () -> singleVarDecl(finalType, inClassDecl, isConst, false, isFinal)));
      }
      return varDecls;
    });
    if (stmts.stmts == null) {
      return null;
    }
    if (stmts.stmts.size() > 1) {
      // Multiple variables so return list of VarDecls
      stmts.isSingleStmt = true;
      return stmts;
    }
    // Single variable so return just that one
    return stmts.stmts.get(0);
  }

  /**
   *# singleVarDecl ::= IDENTIFIER ( EQUAL expression ) ?
   */
  private Stmt.VarDecl singleVarDecl(JactlType type, boolean inClassDecl, boolean isConst, boolean isParameter, boolean isFinal) {
    if (isConst && peek().is(LEFT_SQUARE)) {
      // Catches: const int[] x = [1,2,3] (for example)
      error("Constants can only be simple types", previous());
    }
    skipNewLines();
    Token identifier = markName(() -> {
      Token next = peek();
      if (!next.is(IDENTIFIER)) {
        unexpected("expecting identifier", false, EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE);
        return next.newIdent(next.isKeyword() ? next.getChars() : "<invalid>");
      }
      else {
        return advance();
      }
    }, isParameter ? JactlName.NameType.PARAMETER : inClassDecl ? JactlName.NameType.FIELD : JactlName.NameType.VARIABLE);
    Expr  initialiser = null;
    Token equalsToken = null;
    if (matchAnyIgnoreEOL(EQUAL)) {
      equalsToken = previous();
      skipNewLines();
      Marker rhsMark = tokeniser.mark();
      try {
        initialiser = parseExpression();
        rhsMark.doneExpr(initialiser);
      }
      catch (Throwable throwable) {
        rhsMark.drop();
        throw throwable;
      }
    }

    if ((type.is(UNKNOWN) || isConst) && initialiser == null && !false) {
      if (isConst && peek().is(IDENTIFIER,LEFT_SQUARE) && Character.isUpperCase(identifier.getStringValue().charAt(0))) {
        error("Constants can only be simple types", previous());
      }
      error("Initialiser expression required for '" + (isConst ? "const" : "var") + "' declaration", previous());
    }
    if (type.is(UNKNOWN) && initialiser != null) {
      // Create a new one in case we are in a multi-variable declaration where we need a separate type per variable
      type = createUnknown();
      type.typeDependsOn(initialiser);   // Once initialiser type is known the type will then be known
    }

    return createVarDecl(identifier, type, equalsToken, initialiser, inClassDecl, isConst, isFinal);
  }

  private Stmt.VarDecl createVarDecl(Token identifier, JactlType type, Token assignmentOp, Expr initialiser, boolean inClassDecl, boolean isConst, boolean isFinal) {
    return new Stmt.VarDecl(identifier, Utils.createVarDeclExpr(identifier, type, assignmentOp, initialiser, inClassDecl, isConst, false, isFinal));
  }

  private static Expr.Binary asExpr(JactlType type, Expr expr) {
    return new Expr.Binary(expr, new Token(AS, expr.location), new Expr.TypeExpr(expr.location, type));
  }

  /**
   * <pre>
   *# multiVarDecl ::= DEF LEFT_PAREN type? IDENTIFIER (COMMA type? IDENTIFIER ) * RIGHT_PAREN EQUAL LEFT_SQUARE expression (COMMA expression)* RIGHT_SQUARE
   * </pre>
   */
  private Stmt multiVarDecl(boolean isInClassDecl) {
    expect(DEF);
    expect(LEFT_PAREN);
    List<Triple<Token,JactlType,Token>> identifiers = marked(false, () -> {
      List<Triple<Token,JactlType,Token>> identifierAndTypes = new ArrayList<>();
      while (!matchAnyIgnoreEOL(RIGHT_PAREN)) {
        // Expect a comma if not first one
        if (!identifierAndTypes.isEmpty() && expectOrSkip(COMMA, true, COMMA, EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE) == null && !matchAny(COMMA)) {
          break;
        }
        matchAny(EOL);
        Token typeToken = peek();
        identifierAndTypes.add(Triple.of(typeToken, optionalType(), expectOrNull(true, IDENTIFIER)));
      }
      return identifierAndTypes;
    }, EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE);

    skipNewLines();
    Stmt.Stmts stmts      = new Stmt.Stmts(peek());
    if (peek().is(EQUAL)) {
      Token      equalToken = expect(EQUAL);
      Token      rhsToken   = peek();
      Token      rhsName    = rhsToken.newIdent(Utils.JACTL_PREFIX + "multiAssign" + uniqueVarCnt++);

      Expr rhsExpr = expression();
      Token firstVarTok = null;
      for (Triple<Token, JactlType, Token> p : identifiers) {
        if (p.second.is(UNKNOWN)) {
          Token first = p.first;
          firstVarTok = first;
          break;
        }
      }
      if (firstVarTok != null) {
        if (!(rhsExpr instanceof Expr.ListLiteral)) {
          error("Cannot infer type in multi-assignment (right-hand side is non-list type)", firstVarTok, false);
        }
        // Add a type dependency on type of subexpr of rhs for each "var"
        List<Expr> initialisers = ((Expr.ListLiteral) rhsExpr).exprs;
        for (int i = 0; i < identifiers.size(); i++) {
          JactlType type = identifiers.get(i).second;
          if (type.is(UNKNOWN)) {
            if (i >= initialisers.size()) {
              error("Cannot infer type in multi-assignment from given right-hand side (not enough entries in list)", firstVarTok, false);
            }
            type.typeDependsOn(initialisers.get(i));
          }
        }
      }

      // Create a variable for storing rhs. We don't need it after assignment, but it hangs around until
      // end of current scope - could handle this better but not a high priority since not an actual leak.
      //: def _$jmultiAssignN = expression() as List
      stmts.stmts.add(createVarDecl(rhsName, ANY, equalToken, rhsExpr, isInClassDecl, false, false));
      for (int i = 0; i < identifiers.size(); i++) {
        Token varName = identifiers.get(i).third;
        // def variable = _$jmultiAssignN[i]
        stmts.stmts.add(createVarDecl(varName, identifiers.get(i).second, equalToken,
                                      new Expr.Binary(new Expr.Identifier(rhsName),
                                                      new Token(LEFT_SQUARE, equalToken),
                                                      new Expr.Literal(new Token(INTEGER_CONST, equalToken).setValue(i))),
                                      isInClassDecl, false, false));
      }
    }
    else {
      // No initialisers
      for (int i = 0; i < identifiers.size(); i++) {
        Token varName = identifiers.get(i).third;
        stmts.stmts.add(createVarDecl(varName, identifiers.get(i).second, null, null, isInClassDecl, false, false));
      }
    }
    stmts.isSingleStmt = true;
    return stmts;
  }

  /**
   * <pre>
   *# ifStmt ::= IF LEFT_PAREN condition RIGHT_PAREN statement ( ELSE statement ) ?
   * </pre>
   */
  private Stmt.If ifStmt() {
    Token ifToken = expect(IF);
    expect(LEFT_PAREN);
    Expr cond      = condition(true, RIGHT_PAREN);
    expectOrNull(true, RIGHT_PAREN);
    Stmt trueStmt  = statement();
    Stmt falseStmt = null;
    if (peekIgnoreEolIs(ELSE)) {
      skipNewLines();
      if (matchAny(ELSE)) {
        falseStmt = statement();
      }
    }
    return new Stmt.If(ifToken, cond, trueStmt, falseStmt);
  }

  /**
   *# whileStmt ::= WHILE LEFT_PAREN condition RIGHT_PAREN statement
   */
  private Stmt whileStmt(Token label) {
    Token whileToken = expect(WHILE);
    expect(LEFT_PAREN);
    Expr       cond      = condition(false, RIGHT_PAREN);
    expectOrNull(true, RIGHT_PAREN);
    Stmt.While whileStmt = new Stmt.While(whileToken, cond, label);
    whileStmt.body = statement();
    return stmtBlock(whileToken, whileStmt);
  }

  /**
   *<pre>
   *# doUntilStmt ::= DO BLOCK UNTIL LEFT_PAREN condition RIGHT_PAREN
   *</pre>
   */
  private Stmt doUntilStmt(Token label) {
    Token doToken = peek();
    Expr expr = expression();
    if (expr instanceof Expr.Block) {
      skipNewLines();
      if (matchAnyIgnoreEOL(UNTIL)) {
        expect(LEFT_PAREN);
        Expr       cond      = condition(false, RIGHT_PAREN);
        expectOrNull(true, RIGHT_PAREN);
        Stmt.While whileStmt = new Stmt.While(doToken, cond, label);
        whileStmt.body = ((Expr.Block)expr).block;
        whileStmt.isDoUntil = true;
        return stmtBlock(doToken, whileStmt);
      }
      else if (label != null) {
          error("Labels can only be applied to for, while, and do/until loops", label);
      }
    }
    // Just an ExprStmt that starts with a do block
    return createStmtExpr(expr);
  }

  /**
   * <pre>
   *# forStmt ::= FOR LEFT_PAREN varDeclList ( SEMICOLON condition SEMICOLON commaSeparatedStatements | COLON expr | IN expr ) RIGHT_PAREN statement
   *#             | FOR LEFT_PAREN varDecl ( COLON | IN ) expr RIGHT_PAREN statement
   *              | destructuringForLoop
   * </pre>
   */
  private Stmt forStmt(Token label) {
    Token forToken = expect(FOR);
    expect(LEFT_PAREN);
    skipNewLines();
    Marker mark = tokeniser.mark();
    Stmt.Stmts initialisation = null;
    Expr condition = null;
    Stmt.Stmts updates = null;
    try {
      if (lookahead(() -> switchPattern() != null, () -> peekIgnoreEolIs(COLON,IN))) {
        return destructuringForLoop(forToken, label);
      }
      initialisation = commaSeparatedStatements();
      if (!previous().is(SEMICOLON)) {
        expectOrNull(true, SEMICOLON);
      }
      condition = peekIgnoreEolIs(SEMICOLON,EOF,RIGHT_PAREN) ? new Expr.Literal(new Token(TRUE, previous()))
                                                             : marked(false, () -> condition(false, SEMICOLON));
      expectOrNull(true, SEMICOLON);
      updates = peekIgnoreEolIs(EOF,RIGHT_PAREN) ? null : commaSeparatedStatements();
      if (!peekIgnoreEolIs(EOF)) {
        expectOrNull(true, RIGHT_PAREN);
      }
    }
    catch (CompileError error) {
      // Ignore
    }
    mark.done(Utils.listOf(initialisation,condition,updates));

    Stmt.While whileStmt = new Stmt.While(forToken, condition, label);
    whileStmt.updates = updates;
    matchAny(EOL);
    whileStmt.body = marked(false, this::_statement, EOL, RIGHT_BRACE);

    Predicate<Stmt> isVarAssign = s -> s instanceof Stmt.ExprStmt
                                       && ((Stmt.ExprStmt)s).expr instanceof Expr.VarAssign
                                       && ((Expr.VarAssign)(((Stmt.ExprStmt)s).expr)).operator.is(EQUAL);
    
    Stmt forStmt;
    if (initialisation != null) {
      List<Stmt> initStmts = initialisation.stmts;
      Stmt firstStmt = initStmts.get(0);
      if (firstStmt instanceof Stmt.Stmts) {
        assert initStmts.size() == 1;
        initStmts = ((Stmt.Stmts) firstStmt).stmts;
        initialisation.stmts = initStmts;
        firstStmt = initStmts.get(0);
      }
      JactlType firstVarDeclType = null;
      if (firstStmt instanceof Stmt.VarDecl) {
        Expr.VarDecl firstVarDecl = ((Stmt.VarDecl) firstStmt).declExpr;
        firstVarDeclType = firstVarDecl.type;
      }
      // If first statement is a VarDecl then all statements must be VarAssign that we turn into VarDecl
      // with the same type or else we generate an error.
      if (firstStmt instanceof Stmt.VarDecl && initStmts.size() > 1) {
        Expr.VarDecl firstVarDecl = ((Stmt.VarDecl) firstStmt).declExpr;
        List<Stmt> newInit = new ArrayList<>();
        newInit.add(firstStmt);
        for (int i = 1; i < initStmts.size(); i++) {
          Stmt stmt = initStmts.get(i);
          if (isVarAssign.test(stmt)) {
            Expr.VarAssign varAssign = (Expr.VarAssign) ((Stmt.ExprStmt) stmt).expr;
            newInit.add(createVarDecl(varAssign.identifierExpr.identifier, firstVarDecl.type, varAssign.operator, varAssign.expr, false, false, false));
          }
          else if (stmt instanceof Stmt.VarDecl) {
            newInit.add(stmt);
          }
          else {
            error("Unexpected statement (expecting continuation of variable declaration)", stmt.location);
          }
        }
        initialisation.stmts = newInit;
      }
      // If all statements are VarAssign, we turn them into VarDecls with type OPTIONAL and let Resolver
      // work out which ones are new vars and which ones are reusing existing vars.
      // If there are a mixture of VarAssign and other statements then we don't perform any modifications.
      else {
        boolean allVarAsign = true;
        for (Stmt initStmt : initStmts) {
          if (!isVarAssign.test(initStmt)) {
            allVarAsign = false;
            break;
          }
        }
        if (allVarAsign) {
          List<Stmt> list = new ArrayList<>();
          for (Stmt s : initStmts) {
            Expr.VarAssign varAssign = (Expr.VarAssign) (((Stmt.ExprStmt) s).expr);
            Stmt.VarDecl   varDecl   = createVarDecl(varAssign.identifierExpr.identifier, OPTIONAL, varAssign.operator, varAssign.expr, false, false, false);
            list.add(varDecl);
          }
          initialisation.stmts = list;
          firstVarDeclType = OPTIONAL;
        }
      }
      
      if (firstVarDeclType != null && !firstVarDeclType.is(OPTIONAL)) {
        // If there are typed initialisers then wrap the while loop in a block
        // that has the initialisers as the first statements (this way any vars
        // declared will have a scope that includes only the for/while loop)
        forStmt = stmtBlock(forToken, initialisation, whileStmt);
      }
      else {
        // This means no type specified or we have normal statements.
        // We want scope of any variable declarations to persist after for loop so we
        // keep variable declarations at same scope as while loop.
        initialisation.stmts.add(whileStmt);
        forStmt = initialisation;
      }
    }
    else {
      // If we don't have any initialisation we just turn into a while loop
      forStmt = whileStmt;
    }
    return forStmt;
  }
  
  private Expr[] forInInitialisations(List<Stmt> initStmts, Expr collectionExpr) {
    Token token = collectionExpr.location;
    Expr  iterableExpr = new Expr.ForLoopIterableInit(collectionExpr.location, collectionExpr);
    Token        iterableName = iterableExpr.location.newIdent(Utils.JACTL_PREFIX + "iterable" + uniqueVarCnt);
    JactlType    iterableType = createUnknown();
    iterableType.typeDependsOn(iterableExpr);
    Stmt.VarDecl iterable     = createVarDecl(iterableName, iterableType, new Token(EQUAL, token), iterableExpr, false, false, true);
    Token        iteratorName = iterableExpr.location.newIdent(Utils.JACTL_PREFIX + "iterator" + uniqueVarCnt);
    Expr         iteratorInit = new Expr.ForLoopIteratorInit(iteratorName, iterable.declExpr);
    JactlType    iteratorType = createUnknown();
    iteratorType.typeDependsOn(iteratorInit);
    Stmt.VarDecl iterator     = createVarDecl(iteratorName, iteratorType, new Token(EQUAL, token), iteratorInit, false, false, true);
    initStmts.add(iterable);
    initStmts.add(iterator);
    Expr hasNext = new Expr.ForLoopIterHasNext(iterableExpr.location, iterable.declExpr, iterator.declExpr);
    Expr iterNext = new Expr.ForLoopIterNext(iterableExpr.location, iterable.declExpr, iterator.declExpr);
    return new Expr[]{ iterableExpr, hasNext, iterNext};
  }
  
  /**
   *# destructuringForLoop ::= LEFT_PAREN (listPattern | mapPattern ) RIGHT_PAREN ( COLON | IN ) expr RIGHT_PAREN statement
   */
  private Stmt destructuringForLoop(Token forToken, Token label) {
    Expr pattern = switchPattern();
    Token colonOrIn = expect(COLON,IN);
    Expr collection = expression();
    Token bodyToken = expect(RIGHT_PAREN);

    List<Stmt> initStmts = new ArrayList<>();
    Expr[] iterExprs = forInInitialisations(initStmts, collection);
    Expr iterableExpr = iterExprs[0];
    Expr hasNext      = iterExprs[1];
    Expr iterNext     = iterExprs[2];
    
    Function<Stmt,Stmt.Stmts> maybeWrap = stmt -> {
      if (stmt instanceof Stmt.Stmts) { return (Stmt.Stmts)stmt; }
      Stmt.Stmts stmts = new Stmt.Stmts(stmt.location);
      stmts.stmts.add(stmt);
      return stmts;
    };
    Stmt body  = marked(false, this::_statement, EOL, RIGHT_BRACE);
    if (body == null) {
      // Need something for the result expression of a case statement
      Expr.Literal noop = new Expr.Literal(new Token(TRUE, bodyToken));
      body = new Stmt.ExprStmt(bodyToken, noop);
    }
    bodyToken = body.location;
    Stmt.Block block = body instanceof Stmt.Block ? (Stmt.Block) body 
                                                  : new Stmt.Block(bodyToken, maybeWrap.apply(body));
    Expr.Block bodyExpr = new Expr.Block(bodyToken, block);
    
    // We will use our existing switch statement handling to implement the destructuring for loop
    // by wrapping a switch statement in a while loop
    Stmt.While whileStmt = new Stmt.While(forToken, hasNext, label);
    whileStmt.updates = null;   // Nothing need in update section
    
    List<Pair<Expr,Expr>> patterns = new ArrayList<>();
    patterns.add(Pair.of(pattern, null));
    Expr.SwitchCase switchCase = new Expr.SwitchCase(patterns, bodyExpr, iterNext); 
    
    // For 'in' we allow non-matches to be ignored. For ':' we throw an error
    Expr defaultCase = colonOrIn.is(IN) ? null
                                        : new Expr.InvokeUtility(bodyToken,
                                                                 RuntimeUtils.THROW_RUNTIME_ERROR,
                                                                 Utils.listOf(
                                                                   new Expr.Literal(bodyToken.newLiteral("Element of collection did not match expected pattern")),
                                                                   new Expr.Literal(bodyToken.newLiteral(bodyToken.getSource())),
                                                                   new Expr.Literal(new Token(INTEGER_CONST, bodyToken).setValue(collection.location.getOffset()))
                                                                 ));
    Expr.Switch switchExpr = new Expr.Switch(collection.location, iterNext, Collections.singletonList(switchCase), defaultCase);
    switchExpr.isForStatement = true;
    switchExpr.isResultUsed = false;
    
    whileStmt.body = new Stmt.ExprStmt(bodyToken, switchExpr);

    Stmt.Stmts initialisation = new Stmt.Stmts(pattern.location);
    initialisation.stmts.addAll(initStmts);
    return stmtBlock(forToken, initialisation, whileStmt);
  }

  /**
   * <pre>
   *# commaSeparatedStatements ::= ( statement ( COMMA statement ) * ) ?
   * </pre>
   */
  Stmt.Stmts commaSeparatedStatements() {
    skipNewLines();
    Token start = peek();
    if (start.is(RIGHT_PAREN,SEMICOLON)) {
      return null;
    }
    List<Stmt> stmtList = marked(false, this::commaStatements, EOL, SEMICOLON, RIGHT_PAREN, RIGHT_BRACE, RIGHT_SQUARE);
    Stmt.Stmts stmts = new Stmt.Stmts(start);
    if (stmtList != null) {
      stmts.stmts.addAll(stmtList);
    }
    return stmts;
  }

  private List<Stmt> commaStatements() {
    List<Stmt> stmts = new ArrayList<>();
    stmts.add(_declaration(false));
    while (matchAny(COMMA)) {
      stmts.add(statement());
    }
    return stmts;
  }

  /**
   * <pre>
   *# beginEndBlock ::= (BEGIN | END) block
   * </pre>
   */
  Stmt.Block beginEndBlock() {
    Token blockType = expect(BEGIN, END);
    Stmt.Block block = block(false);
    block.isBeginBlock = blockType.is(BEGIN);
    block.isEndBlock   = blockType.is(END);
    return block;
  }

  /**
   * <pre>
   *# exprStmt ::= expression
   * </pre>
   */
  private Stmt exprStmt() {
    Expr expr = expression();
    // We need to check if exprStmt was a parameterless closure and if so convert back into
    // statement block. The problem is that we can't tell the difference between a closure with
    // no parameters and a code block until after we have parsed them. (If the parameterless
    // closure is called immediately then we know it was a closure and we can tell that it was
    // invoked because expression type won't be a closure.) Otherwise, if the type is a closure
    // and it has no parameters we know it wasn't immediately invoked and we will treat it is a
    // code block.
    if (expr instanceof Expr.Closure) {
      Expr.Closure closure = (Expr.Closure) expr;
      if (closure.noParamsDefined) {
        if (closure.funDecl.block != null) {
          removeItParameter(closure.funDecl.block);
          closure.closureIsBlock = true;
          return closure.funDecl.block;   // Treat closure as code block since no parameters
        }
      }
    }
    Stmt.ExprStmt stmt = createStmtExpr(expr);
    return stmt;
  }

  private Stmt.ExprStmt createStmtExpr(Expr expr) {
    expr.isResultUsed = false;    // Expression is a statement so result not used
    Stmt.ExprStmt stmt = new Stmt.ExprStmt(expr.location, expr);
    return stmt;
  }

  private Stmt.Block stmtBlock(Token startToken, Stmt... statements) {
    Stmt.Stmts stmts = new Stmt.Stmts(startToken);
    stmts.stmts.addAll(Arrays.asList(statements));
    return new Stmt.Block(startToken, stmts);
  }

  /**
   * <pre>
   *# classDecl ::= CLASS IDENTIFIER (EXTENDS className)? LEFT_BRACE
   *#                ( singleVarDecl | STATIC? funDecl | classDecl ) *
   *#               RIGHT_BRACE
   * </pre>
   */
  private Stmt.ClassDecl classDecl() {
    Marker classMark = tokeniser.mark();
    CompileError classError = !isClassDeclAllowed() ? createError("Class declaration not allowed here", peek()) : null;
    try {
      expect(CLASS);
      Token     className      = markName(() -> expect(IDENTIFIER), JactlName.NameType.CLASS);
      Token     baseClassToken = null;
      JactlType baseClass      = null;
      if (matchAny(EXTENDS)) {
        baseClassToken = peek();
        baseClass = marked(true, this::createClass);
      }
      else if (peek().is(IDENTIFIER)) {
        unexpected("Expected 'extends' or '{'", false);
        skipUntil(EOL, EOF, LEFT_BRACE, RIGHT_BRACE);
      }
      Stmt.ClassDecl classDecl = new Stmt.ClassDecl(className, packageName, packageToken, baseClassToken, baseClass, false);
      pushClass(classDecl);
      try {
        Marker     mark = tokeniser.mark();
        Stmt.Block classBlock;
        try {
          skipNewLines();
          Token leftBrace = expect(LEFT_BRACE);
          classBlock = blockBody(leftBrace, RIGHT_BRACE, () -> declaration(true));
          expectOrNull(true, RIGHT_BRACE);
          mark.done(classBlock);
        }
        catch (CompileError error) {
          markError(mark, error);
          return classDecl;
        }

        // We have a block of field, method, and class declarations. We strip out the fields, methods and classes into
        // separate lists:
        List<Stmt> classStmts = classBlock.stmts.stmts;
        List<Stmt.ClassDecl> innerClasses = classBlock.stmts.stmts.stream()
                                                                  .filter(stmt -> stmt instanceof Stmt.ClassDecl)
                                                                  .map(stmt -> (Stmt.ClassDecl) stmt)
                                                                  .collect(Collectors.toList());

        // Since we allow multiple fields in the same declaration we need to check for Stmt.Stmts as well as
        // just Stmt.VarDecl (e.g. int i,j=2  --> Stmt.Stmts(VarDecl i, VarDecl j) so we use flatMap to flatten
        // to a single stream of Stmt objects.
        classDecl.fields = classStmts.stream()
                                     .flatMap(stmt -> stmt instanceof Stmt.Stmts ? ((Stmt.Stmts) stmt).stmts.stream()
                                                                                 : Stream.of(stmt))
                                     .filter(stmt -> stmt instanceof Stmt.VarDecl)
                                     .map(stmt -> (Stmt.VarDecl) stmt)
                                     .collect(Collectors.toList());
        // Create fieldVar map of name to VarDecl
        classDecl.fields.stream()
                        .filter(field -> field.name != null)
                        .forEach(field -> classDecl.fieldVars.put(field.name.getStringValue(), field.declExpr));
        classBlock.functions = classDecl.methods;
        classDecl.innerClasses = innerClasses;
        return classDecl;
      } finally {
        popClass();
      }
    }
    finally {
      if (classError == null) {
        classMark.drop();
      }
      else {
        classMark.error(classError);
      }
    }
  }

  private JactlType createClass() {
    return JactlType.createClass(className(false), context);
  }

  ////////////////////////////////////////////

  // = Expr

  // Binary operators which can also sometimes be the start of an expression. We need to know
  // when we are checking if an expression continues on the next line whether the next operator
  // should be treated as part of the current expression or the start of a new one.
  // NOTE: we include '/' and '/=' since they could indicate start of a regex.
  private static Set<TokenType> exprStartingOps = Utils.setOf(LEFT_SQUARE, LEFT_PAREN, LEFT_BRACE, SLASH, SLASH_EQUAL,
                                                              QUESTION_QUESTION, GRAVE, BANG, MINUS_MINUS, PLUS_PLUS,
                                                              MINUS, PLUS);

  /**
   *# condition ::= expression
   * Used for situations where we need a boolean condition.
   */
  private Expr condition(boolean mandatory, TokenType endOfCond) {
    Marker mark = tokeniser.mark();
    try {
      if (!mandatory) {
        if (peekIgnoreEolIs(endOfCond)) {
          Expr.Literal expr = new Expr.Literal(new Token(TRUE, peek()).setValue(true));
          mark.done(expr);
          return expr;
        }
      }
      Expr expr = ifUnlessExpr(true);
      mark.done(expr);
      return expr;
    }
    catch (CompileError error ) {
      markError(mark, error);
      return null;
    }
  }

  /**
   * <pre>
   *# ifUnlessExpr :== expression (( "if" | "unless" ) expression ) ?
   * </pre>
   */
  private Expr ifUnlessExpr(boolean ignoreEol) {
    Expr  expr = expression(ignoreEol);
    if ((ignoreEol || !previousWas(EOL)) && matchAny(IF,UNLESS)) {
      Token ifToken = previous();
      Expr  condition = expression(ignoreEol);
      Stmt  stmt;
      Stmt.ExprStmt exprStmt = new Stmt.ExprStmt(expr.location, expr);
      if (ifToken.is(IF)) {
        stmt = new Stmt.If(ifToken, condition, exprStmt, null);
      }
      else {
        stmt = new Stmt.If(ifToken, condition, null, exprStmt);
      }
      Stmt.Stmts stmts = new Stmt.Stmts(expr.location);
      stmts.stmts.add(stmt);
      expr = new Expr.Block(expr.location, new Stmt.Block(expr.location, stmts));
    }
    return expr;
  }

  /**
   * <pre>
   *# expression ::= orExpression
   * </pre>
   * Note that we handle special case of regex on its own here.
   * A regex as a single statement or single expr where we expect some kind of condition
   * (such as in an if/while) is turned into "it =~ /regex/" to make it a bit like perl syntax
   * where "/pattern/" means "$_ =~ /pattern/".
   */
  private Expr expression() {
    return expression(false);
  }

  private Expr expression(boolean ignoreEol) {
    return ignoreEol ? (Expr)ignoreNewLines(this::orExpression)
                     : orExpression();
  }

  /**
   * <pre>
   *# orExpression ::= andExpression ( OR andExpression) *
   * </pre>
   */
  private Expr orExpression() {
    Marker mark = tokeniser.mark();
    try {
      Expr expr = andExpression();
      while (matchAnyIgnoreEOL(OR)) {
        expr = new Expr.Binary(expr, new Token(PIPE_PIPE, previous()), andExpression());
        mark.done(expr);
        mark = mark.precede();
      }
      mark.drop();
      return expr;
    }
    catch (CompileError error ) {
      markError(mark, error);
      throw error;
    }
  }

  /**
   * <pre>
   *# andExpression ::= notExpression ( AND notExpression ) *
   * </pre>
   */
  private Expr andExpression() {
    Marker mark = tokeniser.mark();
    try {
      Expr expr = notExpression();
      while (matchAnyIgnoreEOL(AND)) {
        expr = new Expr.Binary(expr, new Token(AMPERSAND_AMPERSAND, previous()), notExpression());
        mark.done(expr);
        mark = mark.precede();
      }
      mark.drop();
      return expr;
    }
    catch (CompileError error ) {
      markError(mark, error);
      throw error;
    }
  }

  /**
   * <pre>
   *# notExpression ::= NOT * (returnExpr | printExpr | dieExpr | BREAK | CONTINUE | expr)
   * </pre>
   */
  private Expr notExpression() {
    Expr expr;
    Marker mark = tokeniser.mark();
    try {
      boolean doMark = true;
      if (matchAnyIgnoreEOL(NOT)) {
        Token notToken = previous();
        expr = new Expr.PrefixUnary(new Token(BANG, notToken), notExpression());
      }
      else {
        doMark = false;
        skipNewLines();
        switch(peek().getType()) {
          case RETURN:               expr = marked(true, this::returnExpr); break;
          case PRINT: case PRINTLN:  expr = marked(true, this::printExpr);  break;
          case DIE:                  expr = marked(true, this::dieExpr);    break;
          case BREAK: case CONTINUE:
            expr = marked(true, () -> {
              Token type  = expect(BREAK, CONTINUE);
              Token label = null;
              if (peek().is(IDENTIFIER)) {
                label = expect(IDENTIFIER);
              }
              return type.is(BREAK) ? new Expr.Break(type, label) : new Expr.Continue(type, label);
            });
            break;
          default:
            expr = parseExpression();
            break;
        }
      }
      if (doMark) {
        mark.done(expr);
      }
      else {
        mark.drop();
      }
      return expr;
    }
    catch (CompileError error ) {
      markError(mark, error);
      throw error;
    }
  }

  /**
   * <pre>
   * expr ::= LEFT_PAREN expr ( COMMA expr ) * RIGHT_PAREN EQUAL expr
   *        | expr operator expr
   *        | expr QUESTION expr COLON expr
   *        | unary
   *        | primary
   * </pre>
   * Parse expressions (mostly binary operations).
   * We parse based on operator precedence. If we reach highest level of precedence
   * then we return a primary().
   * We check whether current level of precedence corresponds to the unary ops and
   * return unary() if that is the case.
   * We allow EOL to be treated as whitespace if we are in a bracketed expression
   * (for example) when it normally could signal the end of a statement.
   */
  private Expr parseExpression() {
    skipNewLines();
    return parseExpression(0);
  }
  
  private static final Expr NOOP = new Expr.Noop(null);
  
  private Expr parseExpression(int precedence) {
    skipNewLines();

    Token operator = peek();

    Expr expr = NOOP;  // Default to Noop so if we get an error we still return something non-null
    try {
      // Check for prefix operators
      // NOTE: when recursing from a prefix operator we pass (precedence - 1) because prefix
      //       operators are right associative.
      switch (operator.getType()) {
        case MINUS: case PLUS:
          if (isPlusMinusNumber()) {
            // Ignore +number or -number where we want to parse as a number rather than as a unary expression
            // This is to allow us to invoke methods on negative numbers (e.g. -6.toBase(2)) which wouldn't
            // work normally since "." has higher precedence than "-". We will ignore here and deal with this
            // in primary().
            expr = primary();
          }
          else {
            advance();
            // Use BANG because it is a unary operator at the right precedence:
            expr = new Expr.PrefixUnary(operator, parseExpression(Utils.precedence(BANG) - 1)); 
          }
          break;
        case QUESTION_QUESTION: case GRAVE: case BANG:
          advance();
          expr = new Expr.PrefixUnary(operator, parseExpression(Utils.precedence(operator)));
          break;
        case MINUS_MINUS: case PLUS_PLUS:
          advance();
          Expr term = parseExpression(Utils.precedence(operator) - 1);   
          if (term instanceof Expr.Binary && ((Expr.Binary) term).operator.is(Utils.fieldAccessOp)) {
            // If we are acting on a field (rather than directly on a variable) then
            // we might need to create intermediate fields etc so turn the inc/dec
            // into the equivalent of:
            //   ++a.b.c ==> a.b.c += 1
            //   --a.b.c ==> a.b.c -= 1
            // That way we can use the lvalue mechanism of creating missing fields if
            // necessary.
            expr = convertToLValue(term, operator, new Expr.Literal(new Token(BYTE_CONST, operator).setValue(1)), false, true);
          }
          else {
            if (term instanceof Expr.Identifier) {
              term.isLValue = true;
            }
            expr = new Expr.PrefixUnary(operator, term);
          }
          break;
        case LEFT_PAREN: {
          if (isCast()) {
            // Type cast. Rather than create a separate operator for each type case we just use the
            // token for the type as the operator if we detect a type cast.
            expect(LEFT_PAREN);
            skipNewLines();
            Token     typeToken = peek();
            JactlType castType  = type(false, false, false, true);
            skipNewLines();
            expect(RIGHT_PAREN);
            expr = new Expr.Cast(typeToken, castType, parseExpression(Utils.precedence(operator) - 1));
            break;
          }
        }
        default:
          expr = primary();
          break;
      }
    
      while (true) {
        operator = peek();
        if (operator.is(EOL)) {
          // If we have a following operator and operator can start its own expression then
          // we assume we have got to end of this expression (unless ignoreEol is true which
          // it will be inside bracketed expressions, or parameter values, etc)
          Token previous = previous();
          Token current  = operator;
          advance();
          operator = peek();
          if (!ignoreEol) {
            if (exprStartingOps.contains(operator.getType())) {
              tokeniser.rewind(previous, current);
              return expr;
            }
          }
        }

        boolean isLeftAssociative = Utils.isLeftAssoc(operator);

        // If precedence of next operator is less than us then we return.
        // This works even if next token is not an operator since non-operators have minimum precedence
        int nextPrecedence = Utils.precedence(operator);
        if (nextPrecedence <= 0 ||
            isLeftAssociative && precedence >= nextPrecedence || 
            !isLeftAssociative && precedence > nextPrecedence) {
          return expr;
        }

        switch (operator.getType()) {
          case INSTANCE_OF: case BANG_INSTANCE_OF: case AS: {
            advanceIgnoreEol();
            Token     token = peek();
            JactlType type  = type(false, false, false, true);
            expr = new Expr.Binary(expr, operator, new Expr.TypeExpr(token, type));
            break;
          }
          case QUESTION: {
            advanceIgnoreEol();
            Expr  trueExpr  = parseExpression(nextPrecedence - 1);
            Token operator2 = expectOrNull(true, COLON);
            Expr  falseExpr = parseExpression(nextPrecedence - 1);
            expr = new Expr.Ternary(expr, operator, trueExpr, operator2, falseExpr);
            break;
          }
          case LEFT_PAREN: case LEFT_BRACE: {
            // Call starts with "(" but sometimes can have just "{" if no args before
            // a closure arg
            List<Expr> arguments = arguments();
            expr = createCallExpr(expr, operator, arguments);
            break;
          }
          case PLUS_PLUS: case MINUS_MINUS: {
            if (expr instanceof Expr.PostfixUnary) {
              unexpected("cannot be used here");
            }
            Expr postfix = new Expr.PostfixUnary(expr, advanceIgnoreEol());
            if (expr instanceof Expr.Binary && ((Expr.Binary) expr).operator.is(Utils.fieldAccessOp)) {
              // If we are acting on a field (rather than directly on a variable) then
              // we might need to create intermediate fields etc so turn the inc/dec
              // into the equivalent of:
              //   a.b.c++ ==> a.b.c += 1
              //   a.b.c-- ==> a.b.c -= 1
              // That way we can use the lvalue mechanism of creating missing fields if
              // necessary.
              // NOTE: for postfix we need the beforeValue if result is being used.
              postfix = convertToLValue(expr, operator, new Expr.Literal(new Token(BYTE_CONST, operator).setValue(1)), true, true);
            }
            else if (expr instanceof Expr.Identifier) {
              expr.isLValue = true;
            }
            expr = postfix;
            break;
          }
          default: {
            advanceIgnoreEol();
            
            // Set flag if next token is '(' so that we can check for x.(y).z below
            boolean bracketedExpression = peek().is(LEFT_PAREN);
            
            Expr rhs;
            switch (operator.getType()) {
              case LEFT_SQUARE: case QUESTION_SQUARE: {
                // '[' and '?[' can be followed by any expression and then a ']'
                // Allow a comma separated list as syntactic sugar for a chain of [][][]...
                rhs = ifUnlessExpr(true);
                while (true) {
                  if (!peekIgnoreEolIs(COMMA)) {
                    break;
                  }
                  expectOrNull(true, COMMA);
                  expr = new Expr.Binary(expr, operator, rhs);
                  operator = new Token(LEFT_SQUARE, previous());  // pretend comma was '['
                  rhs = ifUnlessExpr(true);
                }
                expectOrNull(true, RIGHT_SQUARE);
                break;
              }
              case DOT: case QUESTION_DOT:
                if (peek().is(LEFT_SQUARE, QUESTION_SQUARE)) {
                  unexpected("invalid token after '" + operator.getChars() + "'");
                }
                // Fall through:
              default:
                rhs = parseExpression(nextPrecedence + (isLeftAssociative ? 0 : -1));
            }
            
            // For List/Map literals that are constant values (no expressions) we compile as class
            // static consts if they are used in contexts where it is obvious that the values won't
            // be mutated:
            // I.e. when operator is: 'in', '!in', '==', '!='
            // For '[' and '?[' we can treat them a constant if the result is not a list or map
            // because lists and maps could then be subsequently mutated.
            switch (operator.getType()) {
              case IN: case BANG_IN: case EQUAL_EQUAL: case BANG_EQUAL:
                if (expr.isLiteral() && Utils.isConstListOrMap(expr)) {
                  expr.isConst = true;
                  expr.constValue = getLiteralValue(expr);
                  addClassConstant(expr);
                }
                if (rhs.isLiteral() && Utils.isConstListOrMap(rhs)) {
                  rhs.isConst = true;
                  rhs.constValue = getLiteralValue(rhs);
                  addClassConstant(rhs);
                }
                break;
              case LEFT_SQUARE: case QUESTION_SQUARE:
                if (expr.isLiteral() && Utils.isConstFlatListOrMap(expr)) {
                  expr.isConst = true;
                  expr.constValue = getLiteralValue(expr);
                  addClassConstant(expr);
                }
                break;
            }
            
            // Check for lvalue for assignment operators
            if (operator.getType().isAssignmentLike()) {
              expr = convertToLValue(expr, operator, rhs, false, true);
            }
            else {
              if (operator.is(DOT, QUESTION_DOT) && !bracketedExpression) {
                // Check for '.' and '?.' where we treat identifiers as literals for field access.
                // In other words x.y is the same as x.'y' even if a variable y exists somewhere.
                // Note: we checked for '(' immediately after the '.' so we can use value of y if
                // expression is something like x.(y)
                if (rhs instanceof Expr.Identifier) {
                  rhs = new Expr.Literal(((Expr.Identifier) rhs).identifier);
                }
                else if (rhs instanceof Expr.Literal) {
                  // Make sure unbracketed numbers are treated as strings so x.1.2 is turned into x.'1'.'2'
                  Token value = ((Expr.Literal) rhs).value;
                  if (value.isNot(STRING_CONST,IDENTIFIER)) {
                    if (!value.isKeyword() && !Utils.isDigits(value.getChars())) {
                      error("Invalid value for field - should be bracketed with '()' or be chars or digits only", rhs.location);
                    }
                    else {
                      ((Expr.Literal) rhs).value = value.newLiteral(value.getChars());
                    }
                  }
                }
              }
              
              // If operator is =~ and we had a /regex/ for rhs then since we create "it =~ /regex/"
              // by default, we need to strip off the "it =~" and replace with current one
              if (operator.is(EQUAL_GRAVE, BANG_GRAVE)) {
                if (rhs instanceof Expr.RegexMatch && ((Expr.RegexMatch) rhs).implicitItMatch) {
                  if (rhs instanceof Expr.RegexSubst && operator.is(BANG_GRAVE)) {
                    error("Operator '!~' cannot be used with regex substitution", operator);
                  }
                  Expr.RegexMatch regex = (Expr.RegexMatch) rhs;
                  regex.string = expr;
                  regex.operator = operator;
                  regex.implicitItMatch = false;
                  expr = regex;
                }
                else if (isImplicitRegexSubstitute(rhs)) {
                  if (operator.is(BANG_GRAVE)) {
                    error("Operator '!~' cannot be used with regex substitution", operator);
                  }
                  Expr.RegexSubst regexSubst = (Expr.RegexSubst) ((Expr.VarOpAssign) rhs).expr;
                  regexSubst.implicitItMatch = false;
                  expr = convertToLValue(expr, operator, regexSubst, false, false);
                }
                else {
                  expr = new Expr.RegexMatch(expr, operator, rhs, "", false);
                }
              }
              else {
                expr = new Expr.Binary(expr, operator, rhs);
              }
            }
          }
        }
      }
    }
    catch (CompileError error) {
      skipUntil(EOL, EOF, COMMA);
      return expr;
    }
  }

  private Token markName(Supplier<Token> tokenSupplier, JactlName.NameType type) {
    Marker mark = tokeniser.mark();
    try {
      Token token = tokenSupplier.get();
      if (token == null || isLookahead()) {
        mark.drop();
      }
      else {
        mark.done(new JactlName(token, type));
      }
      return token;
    }
    catch (CompileError error) {
      markError(mark, error);
      throw error;
    }
  }

  private <T> T marked(boolean throwIfError, Supplier<T> lambda, TokenType... skipUntil) {
    return maybeMarked(true, throwIfError, lambda, skipUntil);
  }

  private <T> T maybeMarked(boolean shouldMark, boolean throwIfError, Supplier<T> lambda, TokenType... skipUntil) {
    shouldMark = shouldMark && !isLookahead();
    Marker mark = shouldMark ? tokeniser.mark() : null;
    T item;
    try {
      Token token = peek();
      item = lambda.get();
      if (item != null && shouldMark) {
        markDone(mark, item, token);
      }
      else {
        if (shouldMark) {
          mark.drop();
        }
      }
      return item;
    }
    catch (CompileError error) {
      if (shouldMark) {
        markError(mark, error);
      }
      skipUntil(skipUntil);
      if (isLookahead() || throwIfError) {
        throw error;
      }
      return null;
    }
  }

  private boolean isLookahead() {
    return lookaheadCount > 0;
  }

  private void markDone(Marker mark, Object item, Token token) {
    if (item instanceof Expr) {
      mark.done((Expr)item);
    }
    else if (item instanceof Stmt) {
      mark.done((Stmt)item);
    }
    else if (item instanceof JactlType) {
      mark.done((JactlType)item, token);
    }
    else if (item instanceof List) {
      mark.done((List)item);
    }
    else {
      throw new IllegalStateException("Unexpected type for marking: " + item.getClass().getName());
    }
  }

  private void skipUntil(TokenType... types) {
    skipUntil(Arrays.asList(types));
  }

  private void skipUntil(List<TokenType> types) {
    if (!isLookahead() && !types.isEmpty()) {
      if (previousWas(EOL)) {
        // Special case for EOL if EOL caused the problem and we are skipping until EOL.
        for (TokenType t : types) {
          if (t == EOL) {
            return;
          }
        }
      }
      while (!peek().is(EOF) && peek().isNot(types)) {
        advance();
      }
    }
  }

  private boolean isCast() {
    return peek().is(LEFT_PAREN) && lookahead(() -> matchAny(LEFT_PAREN), () -> type(false, false, false, true) != null, () -> matchAny(RIGHT_PAREN));
  }

  private boolean isPlusMinusNumber() {
    Token current = peek();
    if (!current.is(MINUS,PLUS)) {
      return false;
    }
    Token previous = previous();
    advance();
    boolean result = peek().is(BYTE_CONST, INTEGER_CONST, LONG_CONST, DECIMAL_CONST, DOUBLE_CONST);
    tokeniser.rewind(previous, current);
    return result;
  }

  /**
   * <pre>
   *# newInstance ::= NEW classPathOrIdentifier LEFT_PAREN arguments RIGHT_PAREN
   *#                 | NEW type (LEFT_SQUARE expression RIGHT_SQUARE ) ( LEFT_SQUARE expression RIGHT_SQUARE ) *
   *#                         ( LEFT_SQUARE RIGHT_SQUARE ) *
   * </pre>
   */
  private Expr newInstance() {
    Token     token = expect(NEW);
    JactlType type  = type(true, true, false, true);   // get the type and ignore the square brackets for now
    if (type.is(INSTANCE)) {
      if (peekIgnoreEolIs(LEFT_PAREN)) {
        Token      leftParen = peekIgnoreEOL();
        List<Expr> args      = arguments();
        return Utils.createNewInstance(context, token, type, leftParen, args);
      }
    }
    if (!peekIgnoreEolIs(LEFT_SQUARE)) {
      expectOrSkip(LEFT_SQUARE, false, EOL);
      return Utils.createNewInstance(token, type, Collections.EMPTY_LIST);
    }
    boolean seenEmptyBrackets = false;
    List<Expr> dimensions = new ArrayList<>();
    while (matchAnyIgnoreEOL(LEFT_SQUARE)) {
      type = arrayOf(type);
      if (peek().is(RIGHT_SQUARE) && dimensions.isEmpty()) {
        unexpected("Need a size for array allocation");
      }
      if (matchAnyIgnoreEOL(RIGHT_SQUARE)) {
        seenEmptyBrackets = true;
      }
      else {
        if (!seenEmptyBrackets) {
          // Can't have dimensions after first []
          dimensions.add(marked(true, () -> expression(true), EOL, RIGHT_SQUARE));
        }
        expectOrSkip(RIGHT_SQUARE, true, EOL);
      }
    }
    return Utils.createNewInstance(token, type, dimensions);
  }

  /**
   * <pre>
   *# expressionList ::= expression ( COMMA expression ) *
   * </pre>
   */
  private List<Expr> expressionList(TokenType endToken) {
    List<Expr> exprs = new ArrayList<>();
    while (!matchAnyIgnoreEOL(endToken)) {
      if (!exprs.isEmpty() && expectOrSkip(new TokenType[]{ endToken, COMMA }, true, EOL, COMMA, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE) == null && !matchAny(COMMA)) {
        break;
      }
      exprs.add(ifUnlessExpr(true));
      skipNewLines();
    }
    return exprs;
  }

  /**
   * <pre>
   *# arguments ::= mapEntries | argList
   * </pre>
   */
  private List<Expr> arguments() {
    // Advance past '('
    Token token = peekIgnoreEOL().is(LEFT_PAREN) ? advanceIgnoreEol() : null;
    // Check for named args
    if (token != null) {
      Token next = peekIgnoreEOL();
      if ((next.is(IDENTIFIER) || next.isKeyword()) && lookahead(true, next.getType(), COLON)) {
        // For named args we create a list with single entry being the map literal that represents
        // the name:value pairs.
        List<Expr> entries = marked(false, this::namedArgs, EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE);
        return entries;
      }
    }
    return argList(token);
  }

  private List<Expr> namedArgs() {
    Expr.MapLiteral mapLiteral = mapEntries(RIGHT_PAREN);
    expectOrNull(true, RIGHT_PAREN);
    return Utils.listOf(mapLiteral);
  }

  /**
   * <pre>
   *# argList ::= expressionList ? ( LEFT_BRACE closure RIGHT_BRACE ) *
   * </pre>
   */
  private List<Expr> argList(Token token) {
    List<Expr> args = new ArrayList<>();
    // If we have a token we know we had a LEFT_PAREN
    if (token != null) {
      args.addAll(marked(false, this::argListRightParen, EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE));
    }
    token = peekIgnoreEOL();
    // If closure appears immediately after a function call it is passed as last argument.
    // E.g.:  execNtimes(10) { println it } --> execNtimes(10, { println it })
    // In fact any number of closures immediately following will be added to the args and
    // if the function/closure only takes closures as arguments no parentheses are needed
    // at all.
    // E.g. time{ fib(10) }  -->  time({ fib(10) })
    //      ntimes(10){ fib(10) }{ println "done" }  --> ntimes(10, {fib(10)},{ println "done" })
    if (token.is(LEFT_BRACE)) {
      do {
        args.add(marked(false, this::closure, RIGHT_BRACE, EOL));
      } while (peek().is(LEFT_BRACE));
    }
    return args;
  }

  private List<Expr> argListRightParen() {
    return expressionList(RIGHT_PAREN);
  }

  /**
   * <pre>
   *# primary ::= ((PLUS | MINUS)? INTEGER_CONST | DECIMAL_CONST | DOUBLE_CONST)
   *#           | STRING_CONST
   *#           | TRUE | FALSE | NULL
   *#           | exprString
   *#           | regexSubstitute
   *#           | (IDENTIFIER | DOLLAR_IDENTIFIER | classPath)
   *#           | mapOrListLiteral
   *#           | nestedExpr
   *#           | doBlock
   *#           | closure
   *#           | switchExpr
   *#           | evalExpr
   *#           | newInstance
   * </pre>
   */
  private Expr primary() {
    Token prev = previous();                // Need to know if previous token was a '.' for parsing field names
    skipNewLines();
    return marked(true, prev != null && prev.is(DOT,QUESTION_DOT) ? this::_primaryAfterDot : this::_primaryNotAfterDot);
  }

  private Expr _primaryAfterDot() { return _primary(true); }
  private Expr _primaryNotAfterDot() { return _primary(false); }
  
  private Expr _primary(boolean previousWasDot) {
    Token next = peek();
    switch (next.getType()) {
      case PLUS:          case MINUS:
      case BYTE_CONST:    case INTEGER_CONST: 
      case DOUBLE_CONST:  case LONG_CONST: 
      case TRUE:          case FALSE:
      case STRING_CONST:  case NULL:                         return literal(previousWasDot);

      case DECIMAL_CONST:                                    return decimalLiteral();
      case SLASH: case SLASH_EQUAL: case EXPR_STRING_START:  return exprString();
      case REGEX_SUBST_START:                                return regexSubstitute();
      case LEFT_BRACE:                                       return mapLiteralOrClosure();
      case LEFT_SQUARE:                                      return mapOrListLiteral();
      case LEFT_PAREN:                                       return nestedExpr();
      case EVAL:                                             return evalExpr();
      case NEW:                                              return newInstance();
      case DO:                                               return doBlock();
      case SWITCH:                                           return switchExpr();
      case IDENTIFIER: case DOLLAR_IDENTIFIER:
      case UNDERSCORE: case STAR:                            return classPathOrIdentifier(true);
      case PACKAGE:                                          return unexpected("Package declaration must occur before any other statements", false);
      case IMPORT:                                           return unexpected("Import statements can only occur at start or immediately following package declaration", false);
    }

    if (previousWasDot && peek().isKeyword()) {
      // Allow keywords to be used in dotted paths. E.g: x.y.while.z
      return new Expr.Literal(new Token(STRING_CONST, advance()).setValue(previous().getChars()));
    }

    // Don't throw since we might be in the middle of an expression and we want to return
    // something if we have already parsed part of an expression
    return unexpected("Expected start of expression", false);
  }

  /**
   *# doBlock ::= DO block
   */
  Expr doBlock() {
    expect(DO);
    skipNewLines();
    Expr expr = new Expr.Block(peek(), block(false));
    return expr;
  }

  /**
   *# nestedExpr ::= LEFT_PAREN expression ( COMMA expression ) * RIGHT_PAREN   // for lhs of multi-assignments
   *#              | LEFT_PAREN expression RIGHT_PAREN
   * Returns a single expression or an ExprList if comma separated.
   * Comma-separated expressions can be used in LHS of multi-assignments.
   */
  private Expr nestedExpr() {
    Token      lparen = expect(LEFT_PAREN);
    List<Expr> exprs    = new ArrayList<>();
    // Keep building list while we have COMMA
    do {
      exprs.add(ifUnlessExpr(true));
    } while (matchAnyIgnoreEOL(COMMA));
    skipNewLines();
    expectOrNull(true, RIGHT_PAREN);

    // If only one expression then return it but flag it as having been inside parentheses
    if (exprs.size() == 1) {
      Expr expr = exprs.get(0);
      expr.wasNested = true;
      return expr;
    }
    return new Expr.ExprList(lparen, exprs);
  }

  private Expr.Literal literal(boolean previousWasDot) {
    if (previousWasDot && peek().is(NULL)) {
      // Special case for 'null' when used as field name
      Token current = expect(NULL);
      return new Expr.Literal(current.newLiteral("null"));
    }
    return literal();
  }

  /**
   *# literal ::= plusMinusNumber | BYTE_CONST | INTEGER_CONST | LONG_CONST | DOUBLE_CONST
   *#           | DECIMAL_CONST | STRING_CONST | TRUE | FALSE | NULL
   */
  private Expr.Literal literal() {
    Token current = advance();
    if (current.is(PLUS,MINUS)) {
      return getPlusMinusNumber();
    }
    if (current.is(EXPR_STRING_START)) {
      if (peek().is(EXPR_STRING_END)) {
        current = new Token(STRING_CONST, current).setValue(current.getValue());
        advance();
      }
      else {
        error("Embedded expressions not supported in switch pattern", advance());
      }
    }
    return new Expr.Literal(current);
  }

  private Expr.Literal decimalLiteral() {
    Token current = peek();
    RuntimeUtils.checkDigits((BigDecimal)current.getValue(), context.maxDecimalDigits, current.getSource(), current.getOffset());
    return literal();
  }
  
  private boolean isLiteral() {
    switch (peek().getType()) {
      case PLUS:          case MINUS:
      case BYTE_CONST:    case INTEGER_CONST: case TRUE:
      case DECIMAL_CONST: case DOUBLE_CONST:  case FALSE:
      case STRING_CONST:  case LONG_CONST:    case NULL:
      case EXPR_STRING_START:
        return true;
      default:
        return false;
    }
  }

  /**
   *# plusMinusNumber ::= (PLUS | MINUS) (BYTE_CONST | INTEGER_CONST | LONG_CONST | DOUBLE_CONST | DECIMAL_CONST)
   */
  private Expr.Literal getPlusMinusNumber() {
    Token sign = previous();
    Token num  = expect(BYTE_CONST,INTEGER_CONST,LONG_CONST,DOUBLE_CONST,DECIMAL_CONST);
    if (sign.is(MINUS)) {
      num = new Token(num.getType(), num).setValue(RuntimeUtils.negateNumber(num.getValue(), true, num.getSource(), num.getOffset()));
    }
    return new Expr.Literal(num);
  }

  /**
   * <pre>
   *# classPathOrIdentifier ::= IDENTIFIER | classPath
   * </pre>
   */
  private Expr classPathOrIdentifier(boolean allowDollarDigits) {
    // Can only be classPath if previous token was not "." since we want to avoid treating a.x.y.z.A
    // as a."x.y.z.A" if x.y.z is a package name but a.x.y.z isn't.
    boolean previousIsDot = previousWas(DOT,QUESTION_DOT);
    if (!previousIsDot) {
      Expr classPath = classPath(true);
      if (classPath != null) {
        return classPath;
      }
    }
    Token identifier = allowDollarDigits ? expect(IDENTIFIER, DOLLAR_IDENTIFIER) : expect(IDENTIFIER);
    if (identifier.is(DOLLAR_IDENTIFIER) && !Utils.isDigits(identifier.getStringValue().substring(1))) {
      error("Unexpected token '$': Identifiers cannot begin with '$'", previous());
    }
    // If we are immediately after a '.' or a '?.' then we want a literal string for our field
    // rather than an identifier
    if (previousIsDot) {
      Expr.Literal expr = new Expr.Literal(identifier);
      expr.isField = true;
      return expr;
    }
    return new Expr.Identifier(identifier);
  }

  private Expr.Identifier identifier(TokenType... additionalTypes) {
    Token token = expect(additionalTypes);
    return new Expr.Identifier(token);
  }

  private Expr.Identifier identifierOrNull(TokenType... tokenTypes) {
    Token token = expectOrNull(false, tokenTypes);
    if (token == null) {
      return null;
    }
    return new Expr.Identifier(token);
  }

  /**
   * <pre>
   *# classPath ::= IDENTIFIER DOT IDENTIFIER (DOT IDENTIFIER) *
   * </pre>
   * We look for a class path like: x.y.z.A
   * where x, y, and z are all in lowercase and A begins with an uppercase.
   * If x.y.z is a package name then return single Expr.ClassName with x.y.z.A as the value.
   * Otherwise return null and leave position unchanged.
   */
  private Expr.ClassPath classPath(boolean validatePackageName) {
    List<Token> path  = new ArrayList<>();
    Marker mark = tokeniser.markForRollback();
    try {
      while (matchAny(IDENTIFIER_OR_UPPERCASE_TOKEN)) {
        Token token = previous();
        if (Utils.isLowerCase(token.getStringValue())) {
          path.add(token);
        }
        else {
          if (Utils.isValidClassName(token.getStringValue())) {
            if (!path.isEmpty()) {
              // Build package name
              StringJoiner joiner = new StringJoiner(".");
              for (Token token1 : path) {
                String stringValue = token1.getStringValue();
                joiner.add(stringValue);
              }
              String pkg = joiner.toString();
              if (context.allowHostAccess) {
                Marker hostAccessMark = tokeniser.markForRollback();
                // Check for a host class. We need to parse entire class including nested classes
                // and then validate against the accessHostClassLookup predicate.
                Token outerClass = token;
                List<Token> innerClassPath = new ArrayList();
                Token lastToken = token;
                while (peekIgnoreEolIs(DOT)) {
                  Marker mark2 = tokeniser.markForRollback();
                  matchAnyIgnoreEOL(DOT);
                  if (matchAny(IDENTIFIER) && Utils.isValidClassName(previous().getStringValue())) {
                    lastToken = previous();
                    innerClassPath.add(lastToken);
                  }
                  else {
                    mark2.rollback();
                    break;
                  }
                }
                String fullClassName = pkg + "." + Stream.concat(Stream.of(outerClass.getStringValue()), innerClassPath.stream().map(Token::getStringValue)).collect(Collectors.joining("$"));
                // If not a Jactl package and is a host class
                if (!context.packageExists(pkg) && context.allowHostClassLookup.test(fullClassName)) {
                  Expr.ClassPath classPath = new Expr.ClassPath(path.get(0).newIdent(pkg), outerClass.newIdent(String.join(".", outerClass.getStringValue(), innerClassPath.stream().map(Token::getStringValue).collect(Collectors.joining(".")))));
                  try {
                    classPath.hostClass = Class.forName(fullClassName);
                  }
                  catch (ClassNotFoundException e) {
                    if (Package.getPackage(pkg) == null) {
                      error("No such package '" + pkg + "'", token);
                    }
                    error("Host class not found: " + fullClassName, lastToken);
                  }
                  mark.done(classPath);
                  return classPath;
                }
                // Was not a host class so rollback and continue with standard class path handling
                hostAccessMark.rollback();
              }
              
              // We have a possible class path so check for package name
              if (!validatePackageName || pkg.equals(packageName) || context.packageExists(pkg) || (context.allowHostAccess && Package.getPackage(pkg) != null)) {
                Expr.ClassPath classPath = new Expr.ClassPath(path.get(0).newIdent(pkg), token);
                mark.done(classPath);
                return classPath;
              }
            }
          }
          // not a classpath since class name does not start with upper case, or we had no elements in package path
          mark.rollback();
          return null;
        }
        if (!matchAny(DOT)) {
          mark.rollback();
          return null;
        }
      }
      mark.rollback();
      return null;
    }
    catch (CompileError error ) {
      markError(mark, error);
      throw error;
    }
  }

  private List<Expr> classNameThrows() {
    return className(true);
  }
  
  private List<Expr> classNameNoThrow() {
    return className(false);
  }
  
  /**
   * <pre>
   *# className ::= classPathOrIdentifier ( DOT IDENTIFIER ) *
   * </pre>
   */
  private List<Expr> className(boolean throwIfError) {
    List<Expr> className = new ArrayList<>();

    // Check for lowercase name to check if we have a package name in which case we look for a classpath
    Token next = peek();
    if (next.is(IDENTIFIER) && Utils.isLowerCase(next.getStringValue())) {
      Expr classPath = classPath(false);
      if (classPath == null) {
        unexpected("Expected valid class name", throwIfError, IDENTIFIER);
      }
      else {
        className.add(classPath);
      }
    }

    if (className.isEmpty()) {
      className.add(marked(true, throwIfError ? this::getClassNameIdentifierThrows : this::getClassNameIdentifier));
    }

    // We have already parsed package name if any so now match nested class names X.Y.Z
    while (matchAny(DOT)) {
      if (!peekIgnoreEolIs(IDENTIFIER)) {
        skipNewLines();
        expect(IDENTIFIER);
        break;
      }
      className.add(marked(true, throwIfError ? this::getClassNameIdentifierThrows : this::getClassNameIdentifier));
    };
    return className;
  }

  private Expr.Identifier getClassNameIdentifier() { return getClassNameIdentifier(false); }
  private Expr.Identifier getClassNameIdentifierThrows() { return getClassNameIdentifier(true); }
  
  private Expr.Identifier getClassNameIdentifier(boolean throwIfError) {
    Token  identifier = expect(IDENTIFIER);
    String name       = identifier.getStringValue();
    if (!Utils.isValidClassName(name)) {
      unexpected("Expected valid class name", throwIfError);
    }
    return new Expr.Identifier(identifier);
  }

  /**
   *# mapOrListLiteral ::= mapLiteral | listLiteral
   */
  private Expr mapOrListLiteral() {
    if (isMapLiteral()) {
      return mapLiteral();
    }
    expect(LEFT_SQUARE);
    return listLiteral();
  }

  /**
   * <pre>
   *# listLiteral ::= LEFT_SQUARE ( expression ( COMMA expression ) * ) ? RIGHT_SQUARE
   * </pre>
   */
  private Expr.ListLiteral listLiteral() {
    Token  start = previous();
    Marker mark  = tokeniser.mark();
    Expr.ListLiteral expr = new Expr.ListLiteral(start);
    try {
      while (true) {
        if (peekIgnoreEolIs(RIGHT_SQUARE)) {
          mark.done(expr.exprs);
          expectOrNull(true, RIGHT_SQUARE);
          return expr;
        }
        if (!expr.exprs.isEmpty()) {
          if (!peekIgnoreEolIs(COMMA)) {
            mark.done(expr.exprs);
            expectOrNull(true, COMMA, RIGHT_SQUARE);
            return expr;
          }
          expectOrNull(true, COMMA);
        }
        expr.exprs.add(ifUnlessExpr(true));
      }
    }
    catch (CompileError error) {
      mark.done(expr.exprs);
      skipUntil(EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE);
      return expr;
    }
  }

  private Expr mapLiteralOrClosure() {
    if (isMapLiteral()) {
      return mapLiteral();
    }
    return closure();
  }

  /**
   * <pre>
   *# mapLiteral ::= LEFT_SQUARE COLON RIGHT_SQUARE
   *#              | LEFT_BRACE COLON RIGHT_BRACE
   *#              | LEFT_SQUARE mapEntries RIGHT_SQUARE
   *#              | LEFT_BRACE mapEntries RIGHT_BRACE
   * </pre>
   * Return a map literal. For maps we support Groovy map syntax using "[" and "]"
   * as well as JSON syntax using "{" and "}".
   */
  private Expr.MapLiteral mapLiteral() {
    expect(LEFT_SQUARE, LEFT_BRACE);
    TokenType endToken = previous().is(LEFT_BRACE) ? RIGHT_BRACE : RIGHT_SQUARE;
    Marker mark = tokeniser.mark();
    try {
      Expr.MapLiteral mapLiteral = mapEntries(endToken);
      mark.done(mapLiteral.entries);
      expectOrNull(true, endToken);
      return mapLiteral;
    }
    catch (CompileError error) {
      mark.drop();
      throw error;
    }
  }

  /**
   *# mapEntries ::= mapKey COLON expression (COMMA mapKey COLON expression) *
   */
  private Expr.MapLiteral mapEntries(TokenType endToken) {
    Expr.MapLiteral   expr          = new Expr.MapLiteral(previous());
    boolean           isNamedArgs   = endToken.is(RIGHT_PAREN);
    String            paramOrKey    = isNamedArgs ? "Parameter" : "Map key";
    Map<String, Expr> literalKeyMap = new HashMap<>();
    if (matchAnyIgnoreEOL(COLON)) {
      // Empty map
    }
    else {
      while (!peekIgnoreEolIs(endToken, EOF)) {
        if (!expr.entries.isEmpty()) {
          if (!matchAnyIgnoreEOL(COMMA)) {
            if (endToken.is(RIGHT_BRACE) && expr.entries.size() == 1) {
              unexpected("Label applied to statement that is not for/while/until loop or malformed Map literal using '{}' form.", false);
            }
            unexpected("Was Expecting ','", false);
            skipUntil(COMMA, EOL, RIGHT_PAREN, RIGHT_SQUARE, RIGHT_BRACE);
            if (!matchAnyIgnoreEOL(COMMA)) {
              break;
            }
          }
        }
        Expr   key       = mapKey();
        String keyString = null;
        if (key instanceof Expr.Literal) {
          Expr.Literal literal = (Expr.Literal) key;
          Object       value   = literal.value.getValue();
          if (value instanceof String) {
            keyString = literal.value.getStringValue();
            if (literalKeyMap.containsKey(keyString)) {
              error(paramOrKey + " '" + keyString + "' occurs multiple times", key.location, false);
            }
          }
        }
        else {
          if (isNamedArgs) {
            if (!peekIgnoreEolIs(EOF)) {
              error("Invalid parameter name", advanceIgnoreEol(), false);
              skipUntil(COMMA,COLON,EOL,RIGHT_SQUARE,RIGHT_BRACE,EOF);
            }
            else {
              error("Unexpected end-of-file", peekIgnoreEOL(), false);
              return expr;
            }
          }
        }
        if (expectOrNull(true, COLON) == null) {
          skipUntil(COMMA,COLON,EOL,RIGHT_SQUARE,RIGHT_BRACE,EOF);
        }
        else {
          Expr value = ifUnlessExpr(true);
          expr.entries.add(new Pair(key, value));
          if (keyString != null) {
            literalKeyMap.put(keyString, value);
          }
        }
      }
    }
    expr.isNamedArgs = isNamedArgs;
    // If we have had keys that are only string literals then we create a map based on these string keys.
    // This can be used during named arg validation.
    if (literalKeyMap.size() == expr.entries.size()) {
      expr.literalKeyMap = literalKeyMap;
    }
    return expr;
  }

  /**
   * <pre>
   *# mapKey ::= STRING_CONST | IDENTIFIER | LEFT_PAREN expression RIGHT_PAREN | exprString | keyWord
   * </pre>
   */
  private Expr mapKey() {
    skipNewLines();
    Token token = peek();
    switch (token.getType()) {
      case STRING_CONST: case IDENTIFIER:
        return new Expr.Literal(advance());
      case SLASH: case SLASH_EQUAL: case EXPR_STRING_START:
        return exprString();
      case LEFT_PAREN:  {
        advance();
        Expr expr = ifUnlessExpr(true);
        expect(RIGHT_PAREN);
        return expr;
      }
      case LEFT_SQUARE:
        return mapOrListLiteral();
    }

    if (peek().isKeyword()) {
      advance();
      return new Expr.Literal(previous().newLiteral(previous().getChars()));
    }
    else {
      unexpected("expecting a map key", true);
    }

    return null;
  }

  /**
   * <pre>
   *# exprString ::= EXPR_STRING_START ( DOLLAR_IDENTIFIER | DOLLAR_BRACE blockExpr |
   *#                       STRING_CONST ) * EXPR_STRING_END
   *#              | (SLASH|SLASH_EQUAL) ( IDENTIFIER | DOLLAR_BRACE blockExpr | STRING_CONST ) * SLASH
   * </pre>
   * We parse an expression string delimited by " or """ or /
   * For the / version we treat as a multi-line regular expression and don't support escape chars.
   */
  private Expr exprString() {
    Token startToken = peek();
    Expr exprString = parseExprString();
    // If regex then we don't know yet whether we are part of a "x =~ /regex/" or just a /regex/
    // on our own somewhere. We build "it =~ /regex" and if we are actually part of "x =~ /regex/"
    // our parent (parseExpression()) will convert back to "x =~ /regex/".
    // If we detect at resolve time that the standalone /regex/ has no modifiers and should just
    // be a regular expression string then we will fix the problem then.
    if (startToken.is(SLASH,SLASH_EQUAL)) {
      return new Expr.RegexMatch(new Expr.Identifier(startToken.newIdent(Utils.IT_VAR)),
                                 new Token(EQUAL_GRAVE, startToken),
                                 exprString,
                                 previous().getStringValue(),   // modifiers
                                 true);
    }
    return exprString;
  }

  private Expr.ExprString parseExprString() {
    Token startToken = expect(EXPR_STRING_START,SLASH,SLASH_EQUAL);
    Expr.ExprString exprString = new Expr.ExprString(startToken);
    if (startToken.is(EXPR_STRING_START)) {
      if (!startToken.getStringValue().isEmpty()) {
        // Turn the EXPR_STRING_START into a string literal and make it the first in our expr list
        exprString.exprList.add(new Expr.Literal(new Token(STRING_CONST, startToken)));
      }
    }
    else {
      // We either have / or /= so if /= then add a STRING_CONST of '=' to start of our expression string
      if (startToken.is(SLASH_EQUAL)) {
        exprString.exprList.add(new Expr.Literal(new Token(STRING_CONST, startToken).setValue("=")));
      }
      // Tell tokeniser that the SLASH was actually the start of a regex expression string
      tokeniser.startRegex();
    }
    doParseExprString(exprString, EXPR_STRING_END);
    return exprString;
  }

  private void doParseExprString(Expr.ExprString exprString, TokenType endToken) {
    while (!matchAny(endToken)) {
      if (matchAny(STRING_CONST) && !previous().getStringValue().isEmpty()) {
        exprString.exprList.add(new Expr.Literal(previous()));
      }
      else
      if (matchAny(DOLLAR_IDENTIFIER)) {
        exprString.exprList.add(new Expr.Identifier(previous()));
      }
      else
      if (peek().is(DOLLAR_BRACE)) {
        exprString.exprList.add(exprStringBlockExpr());
      }
      else {
        unexpected("Error in expression string");
      }
    }
  }

  /**
   * <pre>
   *# regexSubstitute ::= REGEX_SUBST_START ( DOLLAR_IDENTIFIER | DOLLAR_BRACE blockExpr RIGHT_BRACE |
   *#                           STRING_CONST ) *
   *#                       REGEX_REPLACE ( DOLLAR_IDENTIFIER | DOLLAR_BRACE blockExpr RIGHT_BRACE |
   *#                           STRING_CONST ) * EXPR_STRING_END
   * </pre>
   */
  private Expr regexSubstitute() {
    Token start = expect(REGEX_SUBST_START);
    Expr.ExprString pattern = new Expr.ExprString(previous());
    doParseExprString(pattern, REGEX_REPLACE);
    Expr.ExprString replace = new Expr.ExprString(previous());
    doParseExprString(replace, EXPR_STRING_END);

    boolean isComplexReplacement = false;

    // We allow variable and expression expansion in the replacement string.
    // If we only have $1,..,$9 expansions we can use the simple approach of
    // letting the regex engine handle the replacements itself. Otherwise,
    // for $10 or $var or ${x + y} type expansions we need to handle the
    // expansion and the string replacement ourselves in the compiler.
    boolean allSimple = true;
    for (Expr expr1 : replace.exprList) {
      if (!isSimpleIdentOrLiteral(expr1)) {
        allSimple = false;
        break;
      }
    }
    if (allSimple) {
      // Replace all capture vars with a String literal so that we leave them unexpanded and let
      // the Java replaceAll deal with them
      for (int i = 0; i < replace.exprList.size(); i++) {
        Expr expr = replace.exprList.get(i);
        if (expr instanceof Expr.Identifier) {
          Token identifier = ((Expr.Identifier)expr).identifier;
          if (identifier.getStringValue().charAt(0) == '$') {
            // Replace with a Literal
            replace.exprList.set(i, new Expr.Literal(new Token(STRING_CONST, identifier)
                                                       .setValue(identifier.getStringValue())));
          }
        }
      }
    }
    else {
      // We have a more complex replacement string
      isComplexReplacement = true;
      for (int i = 0; i < replace.exprList.size(); i++) {
        Expr expr = replace.exprList.get(i);
        if (expr instanceof Expr.Literal) {
          // Remove '\' chars from '\\' and '\$' because we will re-escape them during substitution
          Expr.Literal literal = (Expr.Literal)expr;
          Token        value   = literal.value;
          literal.value = value.newLiteral(value.getStringValue().replaceAll("\\\\([\\\\$])", "$1"));
        }
      }
    }

    final Expr.Identifier itVar    = new Expr.Identifier(start.newIdent(Utils.IT_VAR));
    final Token           operator = new Token(EQUAL_GRAVE, start);
    final String modifiers = previous().getStringValue();
    final Expr.RegexSubst regexSubst = new Expr.RegexSubst(itVar, operator, pattern, modifiers, true, replace, isComplexReplacement);
    // Modifier 'r' forces the substitute to be a value and not override the original variable
    if (modifiers.indexOf(Utils.REGEX_NON_DESTRUCTIVE) != -1) {
      return regexSubst;
    }
    else {
      // Otherwise assign the result back to the original variable/field
      return convertToLValue(itVar,
                             operator,
                             regexSubst,
                             false,
                             false);
    }
  }

  /**
   * Used inside expression strings. If no return statement there is an implicit
   * return on last statement in block that gives the value to then interpolate
   * into surrounding expression string.
   * If the block contains multiple statements we turn it into the equivalent of
   * an anonymous closure invocation. E.g.:
   *   "${stmt1; stmt2; return val}" -&gt; "${ {stmt1;stmt2;return val}() }"
   */
  private Expr exprStringBlockExpr() {
    Marker mark = tokeniser.mark();
    try {
      Stmt.Block block     = block(true);
      Token      leftBrace = block.location;
      if (block.stmts.stmts.size() == 0) {
        Expr expr = new Expr.Literal(new Token(NULL, leftBrace));
        mark.done(expr);
        return expr;
      }
      // If we have a single ExprStmt then our expression is just the expression inside the statement
      if (block.stmts.stmts.size() == 1) {
        Stmt stmt = block.stmts.stmts.get(0);
        // If we have a single "simple" expression (no return, continue, break, and no regex match/substitutes),
        // then we don't have to bother with a separate closure for the block.
        // If there are regex matches or substitutes we create a closure since they might need their own RegexMatcher.
        if (stmt instanceof Stmt.ExprStmt) {
          Expr expr = ((Stmt.ExprStmt) stmt).expr;
          if (isSimple(expr)) {
            expr.isResultUsed = true;
            mark.drop();
            return expr;
          }
        }
      }

      // We have more than one statement or statement is more than just a simple expression so convert
      // block into a parameter-less closure and then invoke it.
      Expr expr = convertBlockToInvokedClosure(block);
      mark.done(expr);
      return expr;
    }
    catch (CompileError error ) {
      markError(mark, error);
      throw error;
    }
  }

  public static Expr convertBlockToInvokedClosure(Stmt.Block block) {
    Stmt.FunDecl closureFunDecl = convertBlockToClosure(block.location, block);
    closureFunDecl.declExpr.isResultUsed = true;
    Expr closure = new Expr.Closure(block.location, closureFunDecl.declExpr, true);
    Expr expr    = createCallExpr(closure, block.location, Utils.listOf());
    return expr;
  }

  /**
   * <pre>
   *# closure ::= LEFT_BRACE (parameters ARROW ) ? block
   * </pre>
   */
  private Expr closure() {
    Token openBrace = advanceIgnoreEol();
    skipNewLines();
    // We need to do a lookahead to see if we have a parameter list or not
    List<Stmt.VarDecl> parameters = parameters(ARROW);
    boolean            noParamsDefined = parameters == null;
    if (noParamsDefined) {
      // No parameter and no "->" so fill in with default "it" parameter
      parameters = Utils.listOf(createItParam(openBrace));
    }
    Stmt.FunDecl funDecl = parseClosure(openBrace, parameters);
    funDecl.declExpr.isResultUsed = true;
    return new Expr.Closure(openBrace, funDecl.declExpr, noParamsDefined);
  }

  /**
   * <pre>
   *# returnExpr ::= RETURN expression
   * </pre>
   */
  private Expr.Return returnExpr() {
    Token location = expect(RETURN);
    Expr expr = isEndOfExpression() ? new Expr.Literal(new Token(NULL, location).setValue(null))
                                    : parseExpression();
    return new Expr.Return(location, expr, null);   // returnType will be set by Resolver
  }

  /**
   * <pre>
   *# printExpr ::= (PRINT | PRINTLN) expr ?
   * </pre>
   */
  private Expr.Print printExpr() {
    Token printToken = expect(PRINT,PRINTLN);
    if (context.disablePrint) {
      error("Use of " + printToken.getChars() + " has been disabled", printToken, false);
    }
    Expr expr = isEndOfExpression() ? new Expr.Literal(new Token(STRING_CONST, printToken).setValue(""))
                                    : parseExpression();
    return new Expr.Print(printToken, expr, printToken.is(PRINTLN));
  }

  /**
   * <pre>
   *# dieExpr ::= DIE expr ?
   * </pre>
   */
  private Expr.Die dieExpr() {
    Token dieToken = expect(DIE);
    if (context.disableDie) {
      error("Use of " + dieToken.getChars() + " has been disabled", dieToken, false);
    }
    Expr expr = isEndOfExpression() ? new Expr.Literal(new Token(STRING_CONST, dieToken).setValue(""))
                                    : parseExpression();
    return new Expr.Die(dieToken, expr);
  }

  /**
   * <pre>
   *# evalExpr ::= EVAL LEFT_PAREN expr ( COMMA expr )? RIGHT_PAREN
   * </pre>
   */
  private Expr.Eval evalExpr() {
    Token evalToken = expect(EVAL);
    if (context.disableEval) {
      error("Use of " + evalToken.getChars() + " has been disabled", evalToken, false);
    }
    expect(LEFT_PAREN);
    Expr script = parseExpression();
    Expr globals = null;
    if (matchAny(COMMA)) {
      globals = parseExpression();
    }
    expect(RIGHT_PAREN);
    return new Expr.Eval(evalToken, script, globals);
  }

  /**
   *# switchExpr ::= SWITCH ( LEFT_PAREN expr RIGHT_PAREN ) ? LEFT_BRACE (switchPatterns|DEFAULT) ARROW expression (SEMICOLON? (switchPatterns|DEFAULT) ARROW expression)* RIGHT_BRACE
   */
  Expr.Switch switchExpr() {
    Token matchToken = expect(SWITCH);
    Expr subject;
    if (matchAny(LEFT_PAREN)) {
      subject = ifUnlessExpr(true);
      expect(RIGHT_PAREN);
    }
    else {
      subject = new Expr.Identifier(matchToken.newIdent(Utils.IT_VAR));
    }
    Token                 leftBrace   = expect(LEFT_BRACE);
    AtomicReference<Expr> defaultCase = new AtomicReference<>();
    List<Expr.SwitchCase> cases       = new ArrayList<>();
    while (!peekIgnoreEolIs(EOF,RIGHT_BRACE)) {
      // Wrap each case in an ExprStmt to help with indenting in Intellij plugin
      marked(true, () -> {
        Token                  nextToken = peek();
        List<Pair<Expr, Expr>> patterns  = null;
        if (matchAnyIgnoreEOL(DEFAULT)) {
          if (defaultCase.get() != null) {
            unexpected("cannot have multiple 'default' cases in switch expression");
          }
        }
        else {
          patterns = switchPatterns();
        }
        Expr expr;
        if (expectOrNull(true, ARROW) != null) {
          expr = ifUnlessExpr(false);
          if (expr instanceof Expr.Closure) {
            expr = convertClosureToBlockExpr(expr);
          }
          expr.isResultUsed = true;
        }
        else {
          expr = new Expr.Noop(previous());
        }
        if (patterns == null) {
          defaultCase.set(expr);
        }
        else {
          Expr.SwitchCase switchCase = new Expr.SwitchCase(patterns, expr, subject);
          cases.add(switchCase);
        }
        matchAnyIgnoreEOL(SEMICOLON, EOL);
        return new Stmt.ExprStmt(nextToken, null);
      });
    }

    // Make sure that patterns that are literals don't occur multiple times (unless they are all guarded
    // or only follow guarded values).
    Set<Object> literals = new HashSet<>();
    cases.stream()
         .flatMap(c -> c.patterns.stream().filter(p -> p.first.isConst))
         .forEach(p -> {
           if (literals.contains(p.first.constValue)) {
             error("Literal match occurs multiple times in switch: " + p.first.constValue, p.first.location, false);
           }
           else if (p.second == null) {
             // Only remember literals that have no 'if'
             literals.add(p.first.constValue);
           }
         });
    expectOrNull(true, RIGHT_BRACE);
    return new Expr.Switch(matchToken, subject, cases, defaultCase.get());
  }

  private Expr convertClosureToBlockExpr(Expr expr) {
    Expr.Closure closure = (Expr.Closure) expr;
    if (closure.noParamsDefined) {
      // Treat closure as code block since no parameters defined
      Stmt.Block block = closure.funDecl.block;
      removeItParameter(block);
      block = (Stmt.Block)setLastResultIsUsed(block);
      expr = new Expr.Block(block.openBrace, block);
      closure.closureIsBlock = true;
    }
    return expr;
  }

  /**
   *# blockExpr ::= block
   */
  private Expr blockExpr() {
    return convertClosureToBlockExpr(closure());
  }

  /**
   *# switchPatterns ::= switchPatternAndExpr ( COMMA switchPatternAndExpr ) *
   */
  private List<Pair<Expr,Expr>> switchPatterns() {
    List<Pair<Expr,Expr>> patterns = new ArrayList<>();
    do {
      patterns.add(switchPatternAndExpr());
    } while (matchAny(COMMA));
    return patterns;
  }

  /**
   *# switchPatternAndExpr ::= switchPattern ( IF expression ) ?
   */
  private Pair<Expr,Expr> switchPatternAndExpr() {
    Expr switchPattern = switchPattern();
    Expr expr = null;
    if (matchAny(IF)) {
      expr = parseExpression();
      expr.isResultUsed = true;
    }
    return Pair.of(switchPattern, expr);
  }

  /**
   *# switchPattern ::= literal
   *#                 | type
   *#                 | className ( LEFT_PAREN mapOrListPattern RIGHT_PAREN ) ?
   *#                 | exprString
   *#                 | UNDERSCORE
   *#                 | IDENTIFIER
   *#                 | listPattern
   *#                 | mapPattern
   *#                 | DOLLAR_IDENTIFIER
   *#                 | DOLLAR_BRACE blockExpr RIGHT_BRACE
   */
  private Expr switchPattern() {
    skipNewLines();
    Marker mark = tokeniser.mark();
    try {
      Expr expr = null;
      if (isLiteral()) {
        expr = literal();
        expr.isConst = true;
        expr.constValue = getLiteralValue(expr);
      }
      else if (peek().is(LEFT_SQUARE)) {
        expr = mapOrListPattern(LEFT_SQUARE, RIGHT_SQUARE, true);
        if (Utils.isConstListOrMap(expr)) {
          expr.isConst = true;
          expr.constValue = getLiteralValue(expr);
          addClassConstant(expr);
        }
      }
      else if (peek().is(SLASH)) {
        Expr.RegexMatch regex = (Expr.RegexMatch) exprString();
        expr = regex;
        if (regex.modifiers.isEmpty()) {
          // Not an actual regex, just a slashy string
          expr = regex.pattern;
        }
      }
      else if (isType()) {
        // Note that we can't actually tell the difference between X.Y.Z being a class name and X.Y.Z being
        // a field Z inside the class X.Y. We build a TypeExpr anyway and let the Resolver take care of it.
        expr = typeOrVarDecl();
        // Check for class name and constructor args (named or not)
        if (expr instanceof Expr.TypeExpr && ((Expr.TypeExpr) expr).typeVal.is(INSTANCE)) {
          skipNewLines();
          if (peek().is(LEFT_PAREN)) {
            expr = new Expr.ConstructorPattern(((Expr.TypeExpr) expr).token, (Expr.TypeExpr) expr, mapOrListPattern(LEFT_PAREN, RIGHT_PAREN, false));
          }
        }
      }
      else if (matchAny(IDENTIFIER)) {
        // If there is just a single identifier we return it. Otherwise, we look for a dotted list of identifiers
        // which would be a static field in a class and tunnel this list of identifiers in a TypeExpr as though
        // it were actually a type.
        // This is because if we had X.Y.Z we would detect it as a type and build a TypeExpr (see previous if)
        // so we also build a TypeExpr if we have X.Y.z
        // The Resolver will take care of checking whether X.Y.Z is an actual field reference or a class name
        // and will also, therefore, cope with X.Y.z
        List<Expr> exprs = new ArrayList<>();
        exprs.add(new Expr.Identifier(previous()));
        while (matchAnyIgnoreEOL(DOT)) {
          expect(IDENTIFIER);
          exprs.add(new Expr.Identifier(previous()));
        }
        expr = exprs.size() == 1 ? exprs.get(0) : new Expr.TypeExpr(exprs.get(0).location, createInstanceType(exprs, context));
      }
      else if (peek().is(UNDERSCORE)) {
        expr = identifier(UNDERSCORE);
      }
      else if (matchAny(DOLLAR_IDENTIFIER)) {
        expr = new Expr.Identifier(previous());
      }
      else if (peekIgnoreEolIs(DOLLAR_BRACE)) {
        expr = blockExpr();
      }
      else if (isCast()) {
        expect(LEFT_PAREN);
        skipNewLines();
        JactlType castType = type(false, false, false, true);
        skipNewLines();
        expect(RIGHT_PAREN);
        if (!isLiteral()) {
          unexpected("Expected simple literal value after type cast");
        }
        Expr.Literal literal = literal();
        literal.isConst = true;
        literal.constValue = castTo(literal.value.getValue(), castType, literal.location);
        literal.value = new Token(JactlContext.typeOf(literal.constValue, context).constTokenType(literal.constValue), literal.location).setValue(literal.constValue);
        expr = literal;
      }
      else {
        unexpected("Expect const or regex or type in match case");
      }
      mark.done(expr);
      return expr;
    }
    catch (CompileError error ) {
      markError(mark, error);
      throw error;
    }
  }

  private Object castTo(Object value, JactlType type, Token token) {
    try {
      return RuntimeUtils.castTo(type.classFromType(), value, true, token.getSource(), token.getOffset());
    }
    catch (JactlError e) {
      error(e.getErrorMessage(), token);
    }
    return null;
  }

  /**
   *# mapOrListPattern ::= mapPattern | listPattern
   */
  private Expr mapOrListPattern(TokenType startToken, TokenType endToken, boolean starAllowed) {
    if (isMapPattern(startToken, starAllowed)) {
      return mapPattern(startToken, endToken, starAllowed);
    }
    return listPattern(startToken, endToken, starAllowed);
  }

  private boolean isMapPattern(TokenType startToken, boolean starAllowed) {
    // Check for start of a Map literal. We need to lookahead to know the difference between
    // a Map literal using '{' and '}' and a statement block or a closure.
    if (!peekIgnoreEOL().is(startToken)) {
      return false;
    }
    return lookahead(() -> {
      if (!matchAnyIgnoreEOL(startToken)) { return false; }
      // Allow '*' as first elem in list of key,value pair if doing pattern match in switch expression
      if (starAllowed && matchAnyIgnoreEOL(STAR)) {
        return matchAnyIgnoreEOL(COMMA) && patternMapKey(starAllowed) != null && matchAnyIgnoreEOL(COLON);
      }
      return matchAnyIgnoreEOL(COLON) ||
             patternMapKey(starAllowed) != null &&
             matchAnyIgnoreEOL(COLON);
    });
  }

  /**
   * <pre>
   *# listPattern ::= LEFT_SQUARE ( switchPattern ( COMMA switchPattern ) * IDENTIFIER? ) ? RIGHT_SQUARE
   * </pre>
   */
  private Expr.ListLiteral listPattern(TokenType startToken, TokenType endToken, boolean starAllowed) {
    Token start = expect(startToken);
    Expr.ListLiteral expr = new Expr.ListLiteral(start);
    while (!matchAnyIgnoreEOL(endToken)) {
      if (expr.exprs.size() > 0) {
        expect(COMMA);
      }
      skipNewLines();
      Expr elemExpr;
      if (starAllowed && matchAnyIgnoreEOL(STAR)) {
        if (matchAnyIgnoreEOL(IDENTIFIER)) {
          Token   identifier = previous();
          // Use token of '*' in place of '=' to flag this as a list wildcard
          elemExpr = new Expr.VarDecl(identifier, new Token(STAR,identifier), null);
          elemExpr.type = JactlType.LIST;
          elemExpr.isResultUsed = false;
        }
        else {
          // Wrap the '*' as an identifier for the moment
          elemExpr = new Expr.Identifier(previous());
        }
      }
      else {
        elemExpr = switchPattern();
      }
      expr.exprs.add(elemExpr);
    }
    return expr;
  }

  /**
   * <pre>
   *# mapPattern ::= LEFT_SQUARE COLON RIGHT_SQUARE
   *#              | LEFT_SQUARE ( patternMapKey COLON switchPattern ) ( COMMA patternMapKey COLON switchPattern ) * RIGHT_SQUARE
   * </pre>
   */
  private Expr.MapLiteral mapPattern(TokenType startToken, TokenType endToken, boolean starAllowed) {
    expect(startToken);
    Expr.MapLiteral mapLiteral = patternMapEntries(endToken, starAllowed);
    return mapLiteral;
  }

  private boolean isExprString() {
    return peek().is(EXPR_STRING_START,SLASH,SLASH_EQUAL);
  }

  /**
   *# patternMapKey ::= STRING_CONST | exprString | IDENTIFIER | STAR
   */
  private Expr patternMapKey(boolean starAllowed) {
    if (isExprString()) {
      Expr expr = exprString();
      // See if we can convert to a const string literal
      if (expr instanceof Expr.RegexMatch && ((Expr.RegexMatch) expr).modifiers.isEmpty()) {
        expr = ((Expr.RegexMatch) expr).pattern;
      }
      if (expr instanceof Expr.ExprString) {
        Expr.ExprString exprString = (Expr.ExprString) expr;
        if (exprString.exprList.size() == 1 && exprString.exprList.get(0) instanceof Expr.Literal) {
          return exprString.exprList.get(0);
        }
      }
      // No conversion possible
      return expr;
    }
    return new Expr.Literal(starAllowed ? expect(STRING_CONST, IDENTIFIER, STAR)
                                        : expect(STRING_CONST, IDENTIFIER));
  }

  private Expr.MapLiteral patternMapEntries(TokenType endToken, boolean starAllowed) {
    Expr.MapLiteral  expr          = new Expr.MapLiteral(previous());
    Map<String,Expr> literalKeyMap = new LinkedHashMap<>();
    if (matchAnyIgnoreEOL(COLON)) {
      // Empty map
      expect(RIGHT_SQUARE);
    }
    else {
      while (!matchAnyIgnoreEOL(endToken)) {
        if (expr.entries.size() > 0) {
          expect(COMMA);
        }
        Expr   key       = patternMapKey(starAllowed);
        String keyString = key instanceof Expr.Literal ? ((Expr.Literal)key).value.getStringValue() : null;
        if (keyString != null && literalKeyMap.containsKey(keyString)) {
          error("Key '" + keyString + "' occurs multiple times", key.location);
        }
        Expr value = null;
        if (keyString == null || !keyString.equals(STAR.asString)) {
          expect(COLON);
          value = switchPattern();
        }
        expr.entries.add(new Pair(key, value));
        if (keyString != null) {
          literalKeyMap.put(keyString, value);
        }
      }
    }
    expr.literalKeyMap = literalKeyMap;
    return expr;
  }

  private Expr typeOrVarDecl() {
    Expr  expr;
    Token token = peek();
    // We either have a type on its own or a type and an identifier for a binding variable
    JactlType type = type(true, false, false, true);
    if (matchAnyIgnoreEOL(IDENTIFIER)) {
      expr = Utils.createVarDeclExpr(previous(), type, new Token(EQUAL, previous()), null, false, false, true, false);
    }
    else {
      // Is a type
      expr = new Expr.TypeExpr(token, type);
    }
    return expr;
  }

  private boolean isType() {
    return lookahead(() -> type(true, false, false, true) != null);
  }

  /////////////////////////////////////////////////

  private Object ignoreNewLines(Supplier<Object> code) {
    boolean currentIgnoreEol = ignoreEol;
    ignoreEol = true;
    try {
      return code.get();
    }
    finally {
      ignoreEol = currentIgnoreEol;
    }
  }

  private boolean isImplicitRegexSubstitute(Expr rhs) {
    if (rhs instanceof Expr.VarOpAssign) {
      Expr expr = ((Expr.VarOpAssign) rhs).expr;
      return expr instanceof Expr.RegexSubst && ((Expr.RegexSubst) expr).implicitItMatch;
    }
    return false;
  }

  private static final TokenType[] endOfExpression = {EOF, AND, OR, RIGHT_BRACE, RIGHT_PAREN, RIGHT_SQUARE, SEMICOLON, IF, UNLESS};
  
  private boolean isEndOfExpression() {
    return peekIsEOL() || peek().is(endOfExpression);
  }

  /**
   * Remove the it parameter declaration from a code block.
   * This is used when converting a closure back into a simple block once we determine that the
   * block is really just a block and not a potential closure declaration.
   * @param block  the code block
   */
  private void removeItParameter(Stmt.Block block) {
    // Allow empty block when there have been errors
    if (!block.stmts.stmts.isEmpty()) {
      // Remove the default parameter declaration for "it" from the statements in the block
      Stmt itParameter = block.stmts.stmts.remove(0);
      if (!(itParameter instanceof Stmt.VarDecl &&
            ((Stmt.VarDecl) itParameter).declExpr.name.getStringValue().equals(Utils.IT_VAR))) {
        throw new IllegalStateException("Internal error: expecting parameter declaration for 'it' but got " + itParameter);
      }
    }
  }

  /**
   * Check that expression is a simple literal or an identifier.
   * If identifier is a capture var then return true only if <= $9
   */
  private boolean isSimpleIdentOrLiteral(Expr expr) {
    if (expr instanceof Expr.Literal)    { return true; }
    if (expr instanceof Expr.Identifier) {
      Expr.Identifier ident = (Expr.Identifier)expr;
      final String    name  = ident.identifier.getStringValue();
      if (name.charAt(0) == '$') {
        // Check if capture arg is greater than $9
        return name.length() <= 2;
      }
      // Any other variable makes this a complex expansion
      return false;
    }
    return false;
  }

  private Stmt.VarDecl createItParam(Token token) {
    return Utils.createParam(token.newIdent(Utils.IT_VAR).setGenerateLineNumber(false), ANY, new Expr.Literal(new Token(NULL, token).setGenerateLineNumber(false)), true, false);
  }

  // Create parameter for class instance initialiser method
  private Stmt.VarDecl createInitParam(Expr.VarDecl varDecl) {
    Stmt.VarDecl paramDecl = Utils.createParam(varDecl.name, varDecl.type, varDecl.initialiser, true, false);
    paramDecl.declExpr.paramVarDecl = varDecl;
    varDecl.initialiser = null;
    return paramDecl;
  }

  private void pushClass(Stmt.ClassDecl classDecl) {
    if (!isLookahead()) { classes.push(classDecl); }
  }

  private void popClass() {
    if (!isLookahead()) { classes.pop(); }
  }

  private Deque<Expr.FunDecl> functionStack() {
    return classes.peek().nestedFunctions;
  }

  private void pushFunDecl(Expr.FunDecl funDecl) {
    if (!isLookahead()) {
      functionStack().push(funDecl);
    }
  }

  private void popFunDecl() {
    if (!isLookahead()) {
      functionStack().pop();
    }
  }

  private Deque<Stmt.Block> blockStack() {
    return functionStack().peek().blocks;
  }

  private void pushBlock(Stmt.Block block) {
    if (!isLookahead() && functionStack().size() > 0) {
      blockStack().push(block);
    }
  }

  private void popBlock() {
    if (!isLookahead() && functionStack().size() > 0) {
      blockStack().pop();
    }
  }

  private void addFunDecl(Stmt.FunDecl funDecl) {
    if (!isLookahead()) {
      if (functionStack().size() == 0) {
        classes.peek().methods.add(funDecl);
      }
      else {
        blockStack().peek().functions.add(funDecl);
      }
    }
  }

  // Add a constant map/list that we will construct only once in class constructor
  private void addClassConstant(Expr expr) {
    assert expr.isConst;
    if (expr instanceof Expr.ListLiteral || expr instanceof Expr.MapLiteral) {
      classes.peek().classConstants.add(expr.constValue);
    }
  }

  /**
   * Class declaration is only allowed in top level block of a script or another class declaration.
   */
  private boolean isClassDeclAllowed() {
    // Function will either be the top level script or the init method of our enclosing class
    return classes.size() == 0 ||
           functionStack().size() == 0 ||                               // class block
           isAtScriptTopLevel();
  }

  private boolean isAtScriptTopLevel() {
    return functionStack().size() == 1 && functionStack().peek().isScriptMain && blockStack().size() == 1;
  }

  private Stmt.FunDecl parseFunDecl(Token start,
                                    boolean expectBrace,
                                    Token name,
                                    JactlType returnType,
                                    List<Stmt.VarDecl> params,
                                    TokenType endToken,
                                    boolean isScriptMain,
                                    boolean isStatic, boolean isFinal) {
    params.forEach(p -> p.declExpr.isExplicitParam = true);
    Expr.FunDecl funDecl     = Utils.createFunDecl(start, name, returnType, params, isStatic, false, isFinal);
    Stmt.FunDecl funDeclStmt = new Stmt.FunDecl(start, funDecl);
    if (!isScriptMain && !funDecl.isClosure()) {
      // Add to functions in block, so we can support forward references during Resolver phase
      // or add to Class if we are in a class declaration
      addFunDecl(funDeclStmt);
    }
    funDecl.isScriptMain = isScriptMain;
    funDecl.block = maybeMarked(!isScriptMain, false, () -> {
      if (expectBrace) { expectOrNull(true, LEFT_BRACE); }
      Stmt.Block block = parseFunctionBody(params, endToken, !isScriptMain, funDecl, start);
      if (expectBrace) { expectOrNull(true, RIGHT_BRACE); }
      return block;
    });
    return funDeclStmt;
  }

  private Stmt.FunDecl parseClosure(Token openBrace, List<Stmt.VarDecl> params) {
    params.forEach(p -> p.declExpr.isExplicitParam = true);
    Expr.FunDecl funDecl     = Utils.createFunDecl(openBrace, null, ANY, params, false, false, true);
    Stmt.FunDecl funDeclStmt = new Stmt.FunDecl(openBrace, funDecl);
    funDecl.block = parseFunctionBody(params, RIGHT_BRACE, true, funDecl, openBrace);
    expectOrNull(true, RIGHT_BRACE);
    return funDeclStmt;
  }

  private Stmt.Block parseFunctionBody(List<Stmt.VarDecl> params, TokenType endToken, boolean throwError, Expr.FunDecl funDecl, Token start) {
    pushFunDecl(funDecl);
    try {
      Stmt.Block block = blockBody(start, endToken, this::declaration);
      insertStmtsInto(params, block);
      return block;
    }
    catch (CompileError error) {
      if (throwError) {
        throw error;
      }
      Stmt.Block block = new Stmt.Block(null, new Stmt.Stmts(null));
      block.stmts.stmts = new ArrayList<>();
      return block;
    }
    finally {
      popFunDecl();
    }
  }

  /**
   * Convert a stmt block into an anonymous closure with no parameters.
   * This is used in expression strings when the embedded expression is more than a simple expression.
   */
  private static Stmt.FunDecl convertBlockToClosure(Token start, Stmt.Block block) {
    return convertBlockToFunction(start, block, ANY, Utils.listOf(), false);
  }

  private static Stmt.FunDecl convertBlockToFunction(Token name, Stmt.Block block, JactlType returnType, List<Stmt.VarDecl> params, boolean isStatic) {
    Expr.FunDecl funDecl = Utils.createFunDecl(name, null, returnType, params, isStatic, false, false);
    insertStmtsInto(params, block);
    funDecl.block = block;
    return new Stmt.FunDecl(name, funDecl);
  }

  private boolean isMapLiteral() {
    // Remember state for rewind
    Token previous = previous();
    Token current  = peekNoEOL();

    try {
      Token open = advanceIgnoreEol();  // '[' or '{'

      // Check for start of a Map literal
      if (!open.is(LEFT_SQUARE, LEFT_BRACE)) {
        return false;
      }

      Token next = advanceIgnoreEol();

      // Check for [:] / {:}
      if (next.is(COLON)) {
        return advanceIgnoreEol().is(open.is(LEFT_SQUARE) ? RIGHT_SQUARE : RIGHT_BRACE);
      }

      if (next.is(STRING_CONST, IDENTIFIER) || next.isKeyword()) {
        next = advanceIgnoreEol();
        if (!next.is(COLON)) {
          return false;
        }
        if (!open.is(LEFT_BRACE)) {
          return true;
        }
        // Check for label immediately following '{'
        next = advanceIgnoreEol();
        if (next.is(WHILE,FOR,DO)) {
          return false;
        }
        return true;
      }

      if (!next.is(EXPR_STRING_START, SLASH, SLASH_EQUAL, LEFT_PAREN, LEFT_SQUARE)) {
        return false;
      }
    }
    finally {
      tokeniser.rewind(previous, current);
    }
    
    // Fall through after rewind if we are still unsure and do an expensive lookahead()
    return lookahead(() -> {
      if (!matchAnyIgnoreEOL(LEFT_SQUARE, LEFT_BRACE)) { return false; }
      TokenType close = previous().is(LEFT_SQUARE) ? RIGHT_SQUARE : RIGHT_BRACE;
      return matchAnyIgnoreEOL(COLON) ||
             mapKey() != null &&
             matchAnyIgnoreEOL(COLON) &&
             // Make sure we are not doing a label for while/for immediately after '{'
             !(close == RIGHT_BRACE && matchAnyIgnoreEOL(WHILE,FOR,DO));
    });
  }

  /////////////////////////////////////////////////

  private Token advance() {
    Token token = tokeniser.advance();
    return token;
  }

  private Token advanceIgnoreEol() {
    skipNewLines();
    Token token = tokeniser.advance();
    return token;
  }

  private Token peek() {
    Token token = tokeniser.peek();
    if (ignoreEol && token.is(EOL)) {
      Token previous = tokeniser.previous();
      Token current  = token;
      advance();
      token = tokeniser.peek();
      tokeniser.rewind(previous, current);
    }
    return token;
  }

  private boolean peekIgnoreEolIs(TokenType type) {
    return peekIgnoreEOL().is(type);
  }
  
  private boolean peekIgnoreEolIs(TokenType... types) {
    return peekIgnoreEOL().is(types);
  }

  private Token peekIgnoreEOL() {
    Token token = tokeniser.peek();
    if (token.is(EOL)) {
      Token previous = tokeniser.previous();
      Token current  = token;
      advance();
      token = tokeniser.peek();
      tokeniser.rewind(previous, current);
    }
    return token;
  }

  private Token peekNoEOL() {
    return tokeniser.peek();
  }

  private boolean peekIsEOL() {
    return peekNoEOL().is(EOL);
  }

  private Token previous() {
    return tokeniser.previous();
  }

  private boolean previousWas(TokenType... types) {
    Token token = previous();
    return token != null && token.is(types);
  }

  private boolean previousWas(TokenType type) {
    Token token = previous();
    return token != null && token.is(type);
  }

  private boolean skipNewLines() {
    matchAny(EOL);
    skipCommentsAndWhiteSpace();
    return true;
  }

  private void skipCommentsAndWhiteSpace() {
    tokeniser.skipCommentsAndWhiteSpace();
  }

  /**
   * Check if next token matches any of the given types. If it matches then consume the token and return true.
   * If it does not match one of the types then return false and stay in current position in stream of tokens.
   *
   * @param types the types to match agains
   * @return true if next token matches, false is not
   */
  private boolean matchAny(TokenType... types) {
    if (ignoreEol) {
      return matchAnyIgnoreEOL(types);
    }

    for (TokenType type : types) {
      if (peek().is(type)) {
        advance();
        return true;
      }
    }
    return false;
  }

  private boolean matchAny(TokenType type) {
    if (ignoreEol) {
      return matchAnyIgnoreEOL(type);
    }
    if (peek().is(type)) {
      advance();
      return true;
    }
    return false;
  }

  private boolean matchAnyNoEOL(TokenType type) {
    if (peekNoEOL().is(type)) {
      advance();
      return true;
    }
    return false;
  }

  private boolean matchAnyNoEOL(TokenType... types) {
    for (TokenType type : types) {
      if (peekNoEOL().is(type)) {
        advance();
        return true;
      }
    }
    return false;
  }

  /**
   * Match any type after optionally consuming EOL. If not match then state is
   * unchanged (including not consuming EOL)
   */
  private boolean matchAnyIgnoreEOL(TokenType... types) {
    // Remember current tokens in case we need to rewind
    Token token  = tokeniser.peek();

    Token previous = null;
    Token current  = null;
    boolean eolConsumed = false;
    if (token.is(EOL)) {
      previous = tokeniser.previous();
      current  = token;
      advance();
      token = tokeniser.peek();
      eolConsumed = true;
    }

    for (TokenType type : types) {
      if (type.is(EOL) && eolConsumed) {
        return true;    // we have already advanced
      }
      if (token.is(type)) {
        advance();
        return true;
      }
    }

    if (eolConsumed) {
      // We have consumed so we need to rewind
      tokeniser.rewind(previous, current);
    }
    return false;
  }

  private boolean matchAnyIgnoreEOL(TokenType type) {
    // Remember current tokens in case we need to rewind
    Token token  = tokeniser.peek();

    Token previous = null;
    Token current  = null;
    boolean eolConsumed = false;
    if (token.is(EOL)) {
      previous = tokeniser.previous();
      current  = token;
      advance();
      token = tokeniser.peek();
      eolConsumed = true;
    }

    if (type.is(EOL) && eolConsumed) {
      return true;    // we have already advanced
    }
    if (token.is(type)) {
      advance();
      return true;
    }

    if (eolConsumed) {
      // We have consumed so we need to rewind
      tokeniser.rewind(previous, current);
    }
    return false;
  }

  private boolean matchKeyWord() {
    if (peek().isKeyword()) {
      advance();
      return true;
    }
    return false;
  }

  /**
   * Return true if next token is an illegal token
   */
  boolean matchError() {
    try {
      peek();
      return false;
    }
    catch (CompileError error) {
      return true;
    }
  }

  /**
   * Provide lookahead by remembering current token and state then checking that the list
   * of lambdas all return true. Each lambda should check for a token or invoke one of the
   * productions to partially parse some syntax. If the token is found or production succeeds
   * in parsing then the lambda should return true. If the lamdba returns false or throws a
   * CompileError then it is deemed to have failed and lookahead stops at that point.
   * If all lambdas succeed then the lookahead succeeds and we return true. If we get an
   * error (exception) or if any of the lamdbas returns false then we return false to
   * indicate that the lookahead has failed.
   * Either way, we rewind to the point where we were at and restore our state.
   * Example usage:
   *   // Check for beginning of a map literal
   *   if (lookahead(() -&gt; matchAny(LEFT_SQUARE),
   *                 () -&gt; mapKey() != null,
   *                 () -&gt; matchAny(COLON)) {
   *     ...
   *   }
   * @param lambdas  array of lambdas returning true/false
   */
  @SafeVarargs
  private final boolean lookahead(Supplier<Boolean>... lambdas) {
    // Remember current state
    Token previous = tokeniser.previous();
    Token current = tokeniser.peek();
    boolean currentIgnoreEol         = ignoreEol;
    List<CompileError> currentErrors = errors.isEmpty() ? errors : new ArrayList<>(errors);

    // Set flag so that we know not to collect state such as functions per block etc
    // while doing a lookahead
    lookaheadCount++;

    try {
      for (Supplier<Boolean> lambda: lambdas) {
        try {
          if (!lambda.get()) {
            return false;
          }
        }
        catch (CompileError e) {
          return false;
        }
      }
      return errors.isEmpty();
    }
    finally {
      // Restore state
      tokeniser.rewind(previous, current);
      errors = currentErrors;
      lookaheadCount--;
      ignoreEol = currentIgnoreEol;
    }
  }

  private boolean lookahead(Supplier<Boolean> lambda) {
    // Remember current state
    Token previous = tokeniser.previous();
    Token current = tokeniser.peek();
    boolean currentIgnoreEol         = ignoreEol;
    List<CompileError> currentErrors = errors.isEmpty() ? errors : new ArrayList<>(errors);

    // Set flag so that we know not to collect state such as functions per block etc
    // while doing a lookahead
    lookaheadCount++;

    try {
      if (!lambda.get()) {
        return false;
      }
      return errors.isEmpty();
    }
    catch (CompileError e) {
      return false;
    }
    finally {
      // Restore state
      tokeniser.rewind(previous, current);
      errors = currentErrors;
      lookaheadCount--;
      ignoreEol = currentIgnoreEol;
    }
  }

  private <T> T tryOrNull(Supplier<T> lambda) {
    // Remember current state
    Token previous = tokeniser.previous();
    Token current = tokeniser.peek();
    boolean currentIgnoreEol         = ignoreEol;
    List<CompileError> currentErrors = errors.isEmpty() ? errors : new ArrayList<>(errors);

    lookaheadCount++;
    
    try {
      T result = lambda.get();
      if (result != null) {
        return result;
      }
    }
    catch (CompileError e) {
    }
    finally {
      lookaheadCount--;
    }
    // Restore state if error or lambda returned null
    tokeniser.rewind(previous, current);
    errors = currentErrors;
    ignoreEol = currentIgnoreEol;
    return null;
  }

  /**
   * Lookahead to check if next tokens match given types in order.
   */
  private boolean lookahead(TokenType type1, TokenType type2) {
    return lookahead(ignoreEol, type1, type2);
  }

  private boolean lookahead(TokenType type1, TokenType type2, TokenType type3) {
    return lookahead(ignoreEol, type1, type2, type3);
  }

  /**
   * Lookahead to check next two tokens match in order, ignoring new lines
   */
  private boolean lookaheadNoEOL(TokenType type1, TokenType type2) {
    return lookahead(false, type1, type2);
  }

  private boolean lookahead(boolean ignoreNewLines, TokenType type1, TokenType type2) {
    Token current  = tokeniser.peek();
    if (!current.is(type1)) {
      return false;
    }
    Token previous = previous();
    if (ignoreNewLines) {
      advanceIgnoreEol();
    }
    else {
      advance();
    }
    boolean result = peek().is(type2);
    tokeniser.rewind(previous, current);
    return result;
  }
  
  private boolean lookahead(boolean ignoreNewLines, TokenType type1, TokenType type2, TokenType type3) {
    Token current  = tokeniser.peek();
    if (!current.is(type1)) {
      return false;
    }
    Token previous = previous();
    try {
      Token next;
      if (ignoreNewLines) {
        next = advanceIgnoreEol();
      }
      else {
        next = advance();
      }
      if (!next.is(type2)) {
        return false;
      }
      if (ignoreNewLines) {
        next = advanceIgnoreEol();
      }
      else {
        next = advance();
      }
      return next.is(type3);
    }
    finally {
      tokeniser.rewind(previous, current);
    }  
  }
  
  /////////////////////////////////////

  private Expr error(String msg, Token token) {
    error(msg, token, true);
    return null;
  }

  private Expr error(String msg, Token token, boolean throwError) {
    Marker mark = tokeniser.mark();
    CompileError error = createError(msg, token);
    markError(mark, error);
    if (lookaheadCount > 0 || throwError) {
      throw error;
    }
    return null;
  }

  private void markError(Marker marker, CompileError err) {
    if (!isLookahead()) {
      marker.error(err);
    }
    else {
      marker.drop();
    }
  }

  private Expr unexpected(String msg) {
    return unexpected(msg, true);
  }

  private Expr unexpected(String msg, boolean throwError) {
    return unexpected(msg, throwError, EOL);
  }

  private static final CompileError LOOKAHEAD_ERROR = new CompileError(Collections.EMPTY_LIST);
  
  private Expr unexpected(String msg, boolean throwError, TokenType... nonConsumable) {
    Marker mark = tokeniser.mark();
    Token token = peek();
    // Don't advance past EOL or other boundary types since we might need to scan to these to recover
    if (!token.is(nonConsumable)) {
      advance();
    }
    CompileError error;
    if (lookaheadCount > 0) {
      error = LOOKAHEAD_ERROR;
    }
    else {
      if (token.is(ERROR)) {
        error = createError(token.getStringValue(), token);
      }
      else if (token.is(EOF)) {
        error = new EOFError("Unexpected end-of-file: " + msg, token, !isLookahead());
      }
      else {
        final String chars = token.is(EOL) ? "new-line" :
                             token.is(EOF) ? "end-of-file" :
                             token.is(EXPR_STRING_START) ? "token " + "'\"'" :
                             token.is(STRING_CONST) ? "token " + "\"'\""
                                                    : "token " + "'" + token.getChars() + "'";
        error = createError("Unexpected " + chars + ": " + msg, token);
      }
    }
    markError(mark, error);
    if (lookaheadCount > 0 || throwError) {
      throw error;
    }
    return new Expr.Noop(token);
  }

  /**
   * Expect one of the given types and generate error if not match. Return the matched token or null if no match.
   *
   * @param ignoreEol
   * @param types     types to match against
   * @return the matched token or null
   */
  private Token expectOrNull(boolean ignoreEol, TokenType... types) {
    if (ignoreEol ? matchAnyIgnoreEOL(types) : matchAnyNoEOL(types)) {
      return previous();
    }
    try {
      if (ignoreEol) {
        skipNewLines();
      }
      expectError(types);
    }
    catch (CompileError ignore) {
    }
    return null;
  }

  private Token expectOrSkip(TokenType type, boolean ignoreEol, TokenType skip1, TokenType skip2, TokenType skip3, TokenType skip4, TokenType skip5) {
    if (ignoreEol ? matchAnyIgnoreEOL(type) : matchAnyNoEOL(type)) {
      return previous();
    }
    try {
      expectError(type);
    }
    catch (CompileError error) {
      if (isLookahead()) {
        throw error;
      }
      skipUntil(skip1, skip2, skip3, skip4, skip5);
    }
    return null;
  }
  
  private Token expectOrSkip(TokenType type, boolean ignoreEol, TokenType skipType) {
    if (ignoreEol ? matchAnyIgnoreEOL(type) : matchAnyNoEOL(type)) {
      return previous();
    }
    try {
      expectError(type);
    }
    catch (CompileError error) {
      if (isLookahead()) {
        throw error;
      }
      skipUntil(skipType);
    }
    return null;
  }
  
  private Token expectOrSkip(TokenType[] types, boolean ignoreEol, TokenType... skipTypes) {
    if (ignoreEol ? matchAnyIgnoreEOL(types) : matchAnyNoEOL(types)) {
      return previous();
    }
    try {
      expectError(types);
    }
    catch (CompileError error) {
      if (isLookahead()) {
        throw error;
      }
      skipUntil(skipTypes);
    }
    return null;
  }

  /**
   * Expect one of the given types and throw an error if no match. Consume and return the token matched.
   *
   * @param types types to match against
   * @return the matched token or throw error if no match
   */
  private Token expect(TokenType... types) {
    if (matchAnyIgnoreEOL(types)) {
      return previous();
    }
    expectError(types);
    return null;
  }

  private void expectError(TokenType... types) {
    if (types.length > 1) {
      unexpected("Expecting one of " +
                 Arrays.stream(types)
                       .map(Enum::toString)
                       .map(t -> "'" + t + "'")
                       .collect(Collectors.joining(", ")));
    }
    else {
      String expected = types[0].is(IDENTIFIER) ? "identifier" : "'" + types[0] + "'";
      unexpected("Expecting " + expected);
    }
  }

  private Token expect(List<TokenType> types) {
    return expect(types.toArray(new TokenType[types.size()]));
  }

  /**
   * Expect one of given types. If not of that type then scan until we match one
   * of the types in the skipUntil list. Then throw error.
   * @param types      expected one of these types
   * @param skipUntil  scan until one of these types if no match
   * @return matched token or throws error
   */
  private Token expect(List<TokenType> types, List<TokenType> skipUntil) {
    try {
      return expect(types.toArray(new TokenType[types.size()]));
    }
    catch (CompileError e) {
      if (!isLookahead()) {
        while (!peek().is(EOF) && !peek().is(skipUntil)) {
          advance();
        }
      }
      throw e;
    }
  }

  private Token peekExpect(TokenType ...types) {
    if (peek().is(types)) {
      return peek();
    }
    expectError(types);
    return null;
  }

  private void consumeUntil(TokenType... types) {
    while (peek().isNot(types)) {
      advance();
    }
  }

  /**
   * Insert given statements at start of stmts for a block
   * @param stmts  list of statements to insert
   * @param block  block in which to insert statements
   */
  private static void insertStmtsInto(List stmts, Stmt.Block block) {
    if (stmts.size() == 0) {
      return;  // Nothing to do
    }
    List<Stmt> originalStmts = block.stmts == null ? Collections.EMPTY_LIST : block.stmts.stmts;
    block.stmts.stmts = new ArrayList<>(stmts);
    block.stmts.stmts.addAll(originalStmts);
  }

  /**
   * We use this to determine whether an embedded expression in an expression string warrants
   * its own closure or not.
   * Return true if expression is a simple expression meaning no return/continue/break statements
   * and no regex matches or substitutes (since we could be in a replace string and further regex
   * matches would need their own RegexMatcher instance).
   */
  private static boolean isSimple(Expr expr) {
    return expr.accept(new Expr.Visitor<Boolean>() {
      boolean isSimple(Expr expr) { return expr.accept(this); }

      @Override public Boolean visitReturn(Expr.Return expr)         { return false; }
      @Override public Boolean visitBreak(Expr.Break expr)           { return false; }
      @Override public Boolean visitContinue(Expr.Continue expr)     { return false; }
      @Override public Boolean visitEval(Expr.Eval expr)             { return false; }
      @Override public Boolean visitBlock(Expr.Block expr)           { return false; }
      @Override public Boolean visitRegexMatch(Expr.RegexMatch expr) { return false; }
      @Override public Boolean visitRegexSubst(Expr.RegexSubst expr) { return false; }

      @Override public Boolean visitNoop(Expr.Noop expr)             { return true; }
      @Override public Boolean visitClosure(Expr.Closure expr)       { return true; }
      @Override public Boolean visitLiteral(Expr.Literal expr)       { return true; }
      @Override public Boolean visitIdentifier(Expr.Identifier expr) { return true; }
      @Override public Boolean visitClassPath(Expr.ClassPath expr)   { return true; }
      @Override public Boolean visitFunDecl(Expr.FunDecl expr)       { return true; }
      @Override public Boolean visitTypeExpr(Expr.TypeExpr expr)     { return true; }
      @Override public Boolean visitInstanceOf(Expr.InstanceOf expr) { return true; }
      @Override public Boolean visitForLoopIterableInit(Expr.ForLoopIterableInit expr) { return true; }
      @Override public Boolean visitForLoopIteratorInit(Expr.ForLoopIteratorInit expr) { return true; }
      @Override public Boolean visitForLoopIterNext(Expr.ForLoopIterNext expr)         { return true; }
      @Override public Boolean visitForLoopIterHasNext(Expr.ForLoopIterHasNext expr)   { return true; }


      @Override public Boolean visitExprList(Expr.ExprList expr)           {
        for (Expr expr1 : expr.exprs) {
          if (!isSimple(expr1)) {
            return false;
          }
        }
        return true;
      }
      @Override public Boolean visitCall(Expr.Call expr)                   {
        if (!isSimple(expr.callee)) return false;
        for (Expr arg : expr.args) {
          if (!isSimple(arg)) {
            return false;
          }
        }
        return true;
      }
      @Override public Boolean visitMethodCall(Expr.MethodCall expr)       {
        if (!isSimple(expr.parent)) return false;
        for (Expr arg : expr.args) {
          if (!isSimple(arg)) {
            return false;
          }
        }
        return true;
      }
      @Override public Boolean visitBinary(Expr.Binary expr)               { return isSimple(expr.left) && isSimple(expr.right);  }
      @Override public Boolean visitTernary(Expr.Ternary expr)             { return isSimple(expr.first) && isSimple(expr.second) && isSimple(expr.third); }
      @Override public Boolean visitPrefixUnary(Expr.PrefixUnary expr)     { return isSimple(expr.expr); }
      @Override public Boolean visitPostfixUnary(Expr.PostfixUnary expr)   { return isSimple(expr.expr); }
      @Override public Boolean visitCast(Expr.Cast expr)                   { return isSimple(expr.expr); }
      @Override public Boolean visitListLiteral(Expr.ListLiteral expr)     {
        for (Expr expr1 : expr.exprs) {
          if (!isSimple(expr1)) {
            return false;
          }
        }
        return true;
      }
      @Override public Boolean visitMapLiteral(Expr.MapLiteral expr)       {
        for (Pair<Expr, Expr> e : expr.entries) {
          if (!isSimple(e.first) || !isSimple(e.second)) {
            return false;
          }
        }
        return true;
      }
      @Override public Boolean visitExprString(Expr.ExprString expr)       {
        for (Expr expr1 : expr.exprList) {
          if (!isSimple(expr1)) {
            return false;
          }
        }
        return true;
      }
      @Override public Boolean visitVarDecl(Expr.VarDecl expr)             { return isSimple(expr.initialiser); }
      @Override public Boolean visitVarAssign(Expr.VarAssign expr)         { return isSimple(expr.expr); }
      @Override public Boolean visitVarOpAssign(Expr.VarOpAssign expr)     { return isSimple(expr.expr); }
      @Override public Boolean visitFieldAssign(Expr.FieldAssign expr)     { return isSimple(expr.field) && isSimple(expr.parent) && isSimple(expr.expr); }
      @Override public Boolean visitFieldOpAssign(Expr.FieldOpAssign expr) { return isSimple(expr.field) && isSimple(expr.parent) && isSimple(expr.expr); }
      @Override public Boolean visitPrint(Expr.Print expr)                 { return isSimple(expr.expr); }
      @Override public Boolean visitDie(Expr.Die expr)                     { return isSimple(expr.expr); }

      @Override public Boolean visitSwitch(Expr.Switch expr) {
        if (!isSimple(expr.subject)) return false;
        for (Expr.SwitchCase switchCase : expr.cases) {
          if (!isSimple(switchCase)) {
            return false;
          }
        }
        return true;
      }

      @Override public Boolean visitSwitchCase(Expr.SwitchCase expr) {
        for (Pair<Expr, Expr> pair : expr.patterns) {
          if (!isSimple(pair.first)) {
            return false;
          }
        }
        return isSimple(expr.result);
      }

      @Override public Boolean visitConstructorPattern(Expr.ConstructorPattern expr) { return false; }

      // These should never occur here since they are never created in Parser (only in Resolver)
      @Override public Boolean visitArrayLength(Expr.ArrayLength expr)       { return true; }
      @Override public Boolean visitArrayGet(Expr.ArrayGet expr)             { return true; }
      @Override public Boolean visitLoadParamValue(Expr.LoadParamValue expr) { return true; }
      @Override public Boolean visitInvokeNew(Expr.InvokeNew expr)           { return true; }
      @Override public Boolean visitDefaultValue(Expr.DefaultValue expr)     { return true; }
      @Override public Boolean visitCheckCast(Expr.CheckCast expr)           { return true; }
      @Override public Boolean visitInvokeFunDecl(Expr.InvokeFunDecl expr)   { return false; }
      @Override public Boolean visitInvokeInit(Expr.InvokeInit expr)         { return false; }
      @Override public Boolean visitInvokeUtility(Expr.InvokeUtility expr)   { return false; }
      @Override public Boolean visitConvertTo(Expr.ConvertTo expr)           { return false; }
      @Override public Boolean visitSpecialVar(Expr.SpecialVar expr)         { return false; }
      @Override public Boolean visitStackCast(Expr.StackCast expr)           { return false; }
    });
  }

  /**
   * Create a Call or MethodCall expr
   */
  private static Expr createCallExpr(Expr callee, Token leftParen, List<Expr> args) {
    callee.isCallee = true;
    if (callee instanceof Expr.Binary) {
      Expr.Binary binary = (Expr.Binary) callee;
      if (binary.operator.is(DOT,QUESTION_DOT)) {
        // Turn into MethodCall if we know method name
        // Get potential method name if right-hand side of '.' is a string or identifier
        String methodName = getStringValue(binary.right);
        if (methodName != null) {
          return new Expr.MethodCall(leftParen, binary.left, binary.operator, methodName, binary.right.location, binary.right, args);
        }
      }
    }
    return new Expr.Call(leftParen, callee, args);
  }

  private static String getStringValue(Expr expr) {
    if (expr instanceof Expr.Literal) {
      Object value = ((Expr.Literal) expr).value.getValue();
      if (value instanceof String) {
        return (String)value;
      }
    }
    return null;
  }

  /**
   * Convert an expression that represents some sort of field path into an assignment
   * expression by converting the expression type into a Expr.FieldAssign component.
   * Note that when a field path occurs on the left-hand side of an assignment-like operator
   * we mark all parts of the path with createIfMissing so that if the map field or list entry
   * is not there we automatically create the entry.
   * The other thing to note is that operators such as '+=', '-=', etc need the value of the
   * left-hand side in order to compute the final value. The rules are that something like
   * <pre>  x += 5</pre>
   * is equivalent to
   * <pre>   x = x + 5</pre>
   * and similarly for all other such operators.
   * <p>
   * We could, therefore, just mutate our AST to replace the 'x += 5' with the equivalent of
   * 'x = x + 5' but for situations like 'a.b.c.d += 5' we have a couple of issues:
   * </p>
   * <ol>
   *  <li>We would duplicate the work to lookup all of the intermediate fields that result in
   *      a.b.c.d, and</li>
   *  <li>If a.b.c.d did not yet exist and we want to create it as part of the assigment we need
   *      to create it with a suitable default value before it can be used on the rhs.</li>
   * </ol>
   * A better solution is to replace our binary expression with something like this:
   * <pre>  new FieldOpAssign(parent = new Binary('a.b.c'),
   *           accessOperator = '.',
   *           field = new Expr('d'),
   *           expr = new Binary(Noop, '+', '5'))</pre>
   * This way we now have a component in our AST that can do all the work of finding the parent
   * and creating any missing subfields just once and load the original value (or create a default
   * value) before evaluating the rest of the expression. Finally it can store the result back
   * into the right field (or element) of the Map/List.
   * @param variable            the lhs of the assignment
   * @param assignmentOperator  the operator
   * @param rhs                 the rhs of the operator
   * @param beforeValue         true if result should be the before value (for postfix ++,--)
   * @param createIfMissing     true if missing fields in field path should be created
   */
  private Expr convertToLValue(Expr variable, Token assignmentOperator, Expr rhs, boolean beforeValue, boolean createIfMissing) {
    if (variable instanceof Expr.ExprList) {
      return convertToLvalue((Expr.ExprList)variable, assignmentOperator, rhs);
    }
    if (variable.wasNested) {
      // If we had "(x)" instead of "x" then we need to treat as a multi-assign to make sure
      // we treat rhs as a list of values in order that "(x) = [1]" gives x a value of 1 rather than [1].
      variable.wasNested = false;
      return convertToLvalue(new Expr.ExprList(variable.location, Utils.listOf(variable)), assignmentOperator, rhs);
    }

    // Get the arithmetic operator type for assignments such as +=, -=
    // If assignment is just = or ?= then arithmeticOp will be null.
    TokenType arithmeticOp   = arithmeticOperator.get(assignmentOperator.getType());

    // Field path is either a BinaryOp whose last operator is a field access operation
    // (map or list lookup), or fieldPath is just an identifier for a simple variable.
    if (variable instanceof Expr.Identifier) {
      if (((Expr.Identifier)variable).identifier.getStringValue().charAt(0) == '$') {
        return error("Capture variable cannot be modified (invalid lvalue)", variable.location);
      }
      variable.isLValue = true;
      if (arithmeticOp == null) {
        // Just a standard = or ?=
        return new Expr.VarAssign((Expr.Identifier) variable, assignmentOperator, rhs);
      }
      final Expr.Noop leftNoop = new Expr.Noop(assignmentOperator);
      if (assignmentOperator.is(EQUAL_GRAVE)) {
        ((Expr.RegexSubst)rhs).string = leftNoop;
        leftNoop.type = JactlType.STRING;
      }
      else {
        Expr.Binary expr = new Expr.Binary(leftNoop, new Token(arithmeticOp, assignmentOperator), rhs);
        expr.originalOperator = assignmentOperator;
        rhs = expr;
      }
      return new Expr.VarOpAssign((Expr.Identifier) variable, assignmentOperator, rhs);
    }

    if (!(variable instanceof Expr.Binary)) {
      return error("Invalid left-hand side for '" + assignmentOperator.getChars() + "' operator (invalid lvalue)", assignmentOperator);
    }

    Expr.Binary fieldPath = (Expr.Binary)variable;

    // Make sure lhs is a valid lvalue
    if (!fieldPath.operator.is(Utils.fieldAccessOp)) {
      return error("Invalid left-hand side for '" + assignmentOperator.getChars() + "' (invalid lvalue)", fieldPath.operator);
    }

    Expr parent = fieldPath.left;

    // Now set createIfMissing flag on all field access operations (but only those at the "top" level)
    // and only up to the last field. So a.b.c only has the a.b lookup changed to set "createIfMissing".
    if (createIfMissing) {
      setCreateIfMissing(parent, fieldPath.operator);
    }

    Token     accessOperator = fieldPath.operator;
    Expr      field          = fieldPath.right;
    field.isLValue = true;

    // If arithmeticOp is null it means we have a simple = or ?=
    if (arithmeticOp == null) {
      return new Expr.FieldAssign(parent, accessOperator, field, assignmentOperator, rhs);
    }

    // For all other assignment ops like +=, -=, *= we extract the arithmetic operation
    // (+, -, *, ...) and create a new Binary expression with null as lhs (since value
    // will come from the field value) and with the arithmetic op as the operation and
    // the original rhs as the new rhs of the binary operation
    Token           operator = new Token(arithmeticOp, assignmentOperator);
    final Expr.Noop leftNoop = new Expr.Noop(operator);
    if (operator.is(EQUAL_GRAVE)) {
      ((Expr.RegexSubst)rhs).string = leftNoop;
    }
    else {
      Expr.Binary binaryExpr = new Expr.Binary(leftNoop, operator, rhs);
      binaryExpr.originalOperator = assignmentOperator;
      rhs = binaryExpr;
    }
    Expr.FieldOpAssign expr = new Expr.FieldOpAssign(parent, accessOperator, field, assignmentOperator, rhs);

    // For postfix ++ and -- of fields where we convert to a.b.c += 1 etc we need the pre value
    // (before the inc/dec) as the result
    expr.isPreIncOrDec = beforeValue;
    return expr;
  }

  /**
   * Convert a multi-assignment into a list of lvalue assignments
   * @param lhsExprs   the list of variables/field expressions to be assigned to
   * @param equalToken the operator
   * @param rhsExpr    the right-hand side (which should result in a list)
   * @return a new Expr.Block expression with the lvalues assignment statements
   */
  private Expr convertToLvalue(Expr.ExprList lhsExprs, Token equalToken, Expr rhsExpr) {
    Token rhsToken   = rhsExpr.location;
    Token rhsName    = rhsToken.newIdent(Utils.JACTL_PREFIX + "multiAssign" + uniqueVarCnt++);

    Stmt.Stmts stmts = new Stmt.Stmts(rhsToken);

    // Create a variable for storing rhs. We don't need it after assignment, but it hangs around until
    // end of current scope - could handle this better but not a high priority since not an actual leak.
    //: def _$jmultiAssignN = expression()
    stmts.stmts.add(createVarDecl(rhsName, ANY, equalToken, rhsExpr, false, false, true));

    List<Expr> lhs = lhsExprs.exprs;
    // For each expression in lhs create a "lvalue = _$jmultiAssignN[i]"
    for (int i = 0; i < lhs.size(); i++) {
      Expr assignExpr = convertToLValue(lhs.get(i),
                                        equalToken,
                                        new Expr.Binary(new Expr.Identifier(rhsName),
                                                       new Token(LEFT_SQUARE, equalToken),
                                                       new Expr.Literal(new Token(INTEGER_CONST, equalToken).setValue(i))),
                                        false,
                                        true);
      assignExpr.isResultUsed = i == lhs.size() - 1;     // Use result of last assignment
      stmts.stmts.add(new Stmt.ExprStmt(lhs.get(i).location, assignExpr));
    }

    Token      lparen = lhsExprs.token;
    Expr.Block block  = new Expr.Block(lparen, new Stmt.Block(lparen, stmts));
    return block;
  }

  private void setCreateIfMissing(Expr expr, Token operator) {
    if (expr instanceof Expr.Binary && ((Expr.Binary)expr).operator.is(Utils.fieldAccessOp)) {
      Expr.Binary binary = (Expr.Binary) expr;
      if (operator.is(DOT, LEFT_SQUARE)) {
        binary.createIfMissing = true;
      }
      setCreateIfMissing(binary.left, binary.operator);
    }
    else if (expr instanceof Expr.Identifier && !operator.is(QUESTION_DOT,QUESTION_SQUARE)) {
      Expr.Identifier identifier = (Expr.Identifier) expr;
      identifier.createIfMissing = true;
      identifier.createAsList    = operator.is(LEFT_SQUARE);
    }
  }

  /**
   * Get the value of a constant expression (Literal or ListLiteral or MapLiteral)
   * @param expr  the expression
   * @return the constant value
   */
  public Object getLiteralValue(Expr expr) {
    try {
      return Utils.literalValue(expr); 
    }
    catch (RuntimeException e) {
      error("Only constant values allowed for cases of match expressions", expr.location);
      return null;
    }
  }

  private Stmt setLastResultIsUsed(Stmt stmt) {
    Supplier<Stmt> nullStmt = () -> new Stmt.ExprStmt(stmt.location, new Expr.Literal(new Token(NULL, stmt.location).setValue(null)));

    return stmt.accept(new Stmt.Visitor<Stmt>() {
      @Override public Stmt visitStmts(Stmt.Stmts stmt) {
        if (stmt.stmts.isEmpty()) {
          stmt.stmts.add(nullStmt.get());
        }
        int index = stmt.stmts.size() - 1;
        stmt.stmts.set(index, setLastResultIsUsed(stmt.stmts.get(index)));
        return stmt;
      }

      @Override public Stmt visitBlock(Stmt.Block stmt) {
        // Special case for while block
        boolean hasWhileStmt = false;
        for (Stmt s : stmt.stmts.stmts) {
          if (s instanceof Stmt.While) {
            hasWhileStmt = true;
            break;
          }
        }
        if (hasWhileStmt) {
          Stmt.Stmts stmts = new Stmt.Stmts(stmt.location);
          stmts.stmts.add(stmt);
          stmts.stmts.add(setLastResultIsUsed(nullStmt.get()));
          return stmts;
        }

        stmt.stmts = (Stmt.Stmts)setLastResultIsUsed(stmt.stmts);
        return stmt;
      }

      @Override public Stmt visitIf(Stmt.If stmt) {
        stmt.trueStmt  = stmt.trueStmt == null ? nullStmt.get() : stmt.trueStmt;
        stmt.falseStmt = stmt.falseStmt == null ? nullStmt.get() : stmt.falseStmt;
        stmt.trueStmt  = setLastResultIsUsed(stmt.trueStmt);
        stmt.falseStmt = setLastResultIsUsed(stmt.falseStmt);
        return stmt;
      }

      @Override public Stmt visitClassDecl(Stmt.ClassDecl stmt) { return null; }
      @Override public Stmt visitImport(Stmt.Import stmt)       { return null; }

      @Override public Stmt visitVarDecl(Stmt.VarDecl stmt) {
        stmt.declExpr.isResultUsed = true;
        return stmt;
      }

      @Override public Stmt visitFunDecl(Stmt.FunDecl stmt) {
        stmt.declExpr.isResultUsed = true;
        return stmt;
      }

      @Override public Stmt visitWhile(Stmt.While stmt) { return stmt; }

      @Override public Stmt visitReturn(Stmt.Return stmt) {
        return stmt;
      }

      @Override public Stmt visitExprStmt(Stmt.ExprStmt stmt) {
        stmt.expr.isResultUsed = true;
        return stmt;
      }

      @Override public Stmt visitThrowError(Stmt.ThrowError stmt) {
        return stmt;
      }
    });
  }

  private CompileError createError(String msg, Token token) {
    return new CompileError(msg, token, !isLookahead());
  }

  private static final Map<TokenType,TokenType> arithmeticOperator =
    Utils.mapOf(PLUS_PLUS,                 PLUS,
                MINUS_MINUS,               MINUS,
                PLUS_EQUAL,                PLUS,
                MINUS_EQUAL,               MINUS,
                STAR_EQUAL,                STAR,
                SLASH_EQUAL,               SLASH,
                PERCENT_EQUAL,             PERCENT,
                PERCENT_PERCENT_EQUAL,     PERCENT_PERCENT,
                AMPERSAND_EQUAL,           AMPERSAND,
                PIPE_EQUAL,                PIPE,
                ACCENT_EQUAL,              ACCENT,
                DOUBLE_LESS_THAN_EQUAL,    DOUBLE_LESS_THAN,
                DOUBLE_GREATER_THAN_EQUAL, DOUBLE_GREATER_THAN,
                TRIPLE_GREATER_THAN_EQUAL, TRIPLE_GREATER_THAN,
                EQUAL_GRAVE,               EQUAL_GRAVE);

  /*
   *# keyWord ::= UNDERSCORE | DEF | VAR | BOOLEAN | BYTE | INT | LONG | DOUBLE | DECIMAL | STRING | OBJECT | VOID
   *#           | MAP | LIST | FOR | IF | UNLESS | WHILE | ELSE | CONTINUE | BREAK | CLASS | INTERFACE | EXTENDS
   *#           | IMPLEMENTS | PACKAGE | STATIC | IMPORT | AS | TRUE | FALSE | NULL | IN | INSTANCE_OF | RETURN
   *#           | NEW | AND | OR | NOT | DO | PRINT | PRINTLN | BEGIN | END | DIE | EVAL | FINAL | CONST | SEALED
   *#           | SWITCH | DEFAULT
   */

  /**
   * Genearate the EBNF for expressions based on operator precedence.
   * Generates this content:
   *<pre>
   *# expr ::= expr1 ( (EQUAL | QUESTION_EQUAL | STAR_EQUAL | SLASH_EQUAL | PERCENT_EQUAL | PERCENT_PERCENT_EQUAL | PLUS_EQUAL | MINUS_EQUAL | DOUBLE_LESS_THAN_EQUAL | DOUBLE_GREATER_THAN_EQUAL | TRIPLE_GREATER_THAN_EQUAL | AMPERSAND_EQUAL | PIPE_EQUAL | ACCENT_EQUAL) expr1 ) *
   *# expr1 ::= expr2a ( QUESTION expr2a COLON expr2a ) ?
   *# expr2a ::= ( expr2 QUESTION_COLON )* expr2
   *# expr2 ::= ( expr3 PIPE_PIPE )* expr3
   *# expr3 ::= ( expr4 AMPERSAND_AMPERSAND )* expr4
   *# expr4 ::= ( expr5 PIPE )* expr5
   *# expr5 ::= ( expr6 ACCENT )* expr6
   *# expr6 ::= ( expr7 AMPERSAND )* expr7
   *# expr7 ::= ( expr8 (EQUAL_EQUAL | BANG_EQUAL | COMPARE | EQUAL_GRAVE | BANG_GRAVE | TRIPLE_EQUAL | BANG_EQUAL_EQUAL) )* expr8
   *# expr8 ::= ( expr9 (LESS_THAN | LESS_THAN_EQUAL | GREATER_THAN | GREATER_THAN_EQUAL | INSTANCE_OF | BANG_INSTANCE_OF | IN | BANG_IN | AS) )* expr9
   *# expr9 ::= ( expr10 (DOUBLE_LESS_THAN | DOUBLE_GREATER_THAN | TRIPLE_GREATER_THAN) )* expr10
   *# expr10 ::= ( expr11 (MINUS | PLUS) )* expr11
   *# expr11 ::= ( expr12 (STAR | SLASH | PERCENT | PERCENT_PERCENT) )* expr12
   *# expr12 ::= (QUESTION_QUESTION | GRAVE | BANG | MINUS_MINUS | PLUS_PLUS | MINUS | PLUS)? unary
   *# expr13 ::= ( primary (DOT | QUESTION_DOT | LEFT_SQUARE | QUESTION_SQUARE | LEFT_PAREN | LEFT_BRACE) )* primary
   *# unary ::= expr13 (MINUS_MINUS|PLUS_PLUS)?
   *</pre>
   * @param args args
   */
  public static void main(String[] args) {
    System.out.println("  /*");
    int i = 0;
    int count = Utils.operatorsByPrecedence.size();
    String unaryNext = null;
    for (Pair<Boolean,TokenType[]> pair: Utils.operatorsByPrecedence) {
      String current   = "expr";
      if (i > 0) {
        current += i;
      }
      String next      = i+1 == count ? "primary" : "expr" + (i + 1);
      String operators = Arrays.stream(pair.second).map(Enum::name).collect(Collectors.joining(" | "));
      if (pair.second.length > 1) {
        operators = "(" + operators + ")";
      }
      System.out.print("  *# ");
      if (Utils.unaryOps.equals(pair.second)) {
        System.out.println(current + " ::= " + operators + "? unary");
        unaryNext = next;
      }
      else {
        List<TokenType> ops = Arrays.asList(pair.second);
        if (ops.remove(QUESTION)) {
          System.out.println(current + " ::= " + next + "a ( QUESTION " + next + "a COLON " + next + "a ) ?");
          current = next + "a";
          operators = ops.stream().map(Enum::name).collect(Collectors.joining(" | "));
          System.out.print("  *# ");
        }
        if (pair.first) {
          // Left associative
          System.out.println(current + " ::= ( " + next + " " + operators + " )* " + next);
        }
        else {
          // Right associative
          System.out.println(current + " ::= " + next + " ( " + operators + " " + next + " ) *");
        }
      }
      i++;
    }
    System.out.println("  *# unary ::= " + unaryNext + " (MINUS_MINUS|PLUS_PLUS)?");
    System.out.println("  */");
  }
}
