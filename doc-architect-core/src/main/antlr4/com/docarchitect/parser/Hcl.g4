/*
 * The language of Terraform and OpenTofu.
 *
 * This grammar finds blocks, attributes and brackets. It doesn't check expressions, so files that use newer functions or
 * operators can be read too. HclFile replaces heredocs by strings first, because their end is a word that they choose.
 */
grammar Hcl;

file : (statement | NL)* EOF ;

statement : attribute | block ;

attribute : ID '=' term+ ;

block : ID label* '{' (statement | NL)* '}' ;

label : STRING | ID ;

term : brackets | STRING | NUMBER | ID | '.' | ':' | OPERATOR | OTHER ;

/** Lists, objects, groups and arguments. Lines can end anywhere in them. */
brackets
    : '[' (term | ',' | '=' | NL)* ']'
    | '{' (term | ',' | '=' | NL)* '}'
    | '(' (term | ',' | '=' | NL)* ')'
    ;

STRING : '"' ('\\' . | INTERPOLATION | ~["\\\r\n])* '"' ;
fragment INTERPOLATION : [$%] BRACES ;
fragment BRACES : '{' (STRING | BRACES | ~["{}])* '}' ;

COMMENT : ('#' ~[\r\n]* | '//' ~[\r\n]* | '/*' .*? '*/') -> skip ;
NUMBER : [0-9]+ ('.' [0-9]+)? ([eE] [+-]? [0-9]+)? ;
ID : [\p{L}_] [\p{L}\p{N}_-]* ;
OPERATOR : '==' | '!=' | '<=' | '>=' | '=>' | '&&' | '||' | '...' | [-+*/%!<>?] ;
NL : '\r'? '\n' ;
SPACE : [ \t\u00A0\uFEFF]+ -> skip ;
OTHER : . ;
