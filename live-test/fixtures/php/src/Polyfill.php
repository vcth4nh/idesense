<?php
// A polyfill pair: one function with two declarations, each behind a guard,
// as a library declares a function that the runtime can already have. Go to
// Declaration at the call in the last function offers both declarations.

if (!function_exists('polyPad')) {
    function polyPad(string $text): string
    {
        return $text . ' ';
    }
}

if (!function_exists('polyPad')) {
    function polyPad(string $text): string
    {
        return ' ' . $text;
    }
}

function polyPadCaller(): string
{
    return polyPad('a');
}
