<?php
// Name anchors of the symbol parameter: a field and a method with one name in
// a class and in a trait, and a class whose name starts with the name of the
// first class and has a field with the same name.
namespace Demo;

// The field and the method share the name code; issued is a static field.
class Ticket
{
    public string $code = '';

    public static int $issued = 0;

    public function code(): string
    {
        return $this->code;
    }
}

// Not related to the class above: only its name starts with that name.
class TicketCode
{
    public string $code = '';
}

// A trait with a field and a method of one name.
trait HasTag
{
    protected string $tag = '';

    public function tag(): string
    {
        return $this->tag;
    }
}
