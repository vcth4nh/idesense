// Hosts a supertype that two branches of one hierarchy share, and that has a
// supertype of its own: SharedBase is below SharedLeft and below SharedRight.
// The Type Hierarchy of the IDE shows SharedRoot below each SharedBase, and
// SharedSub below each SharedBoth.
package demo;

interface SharedRoot {}

interface SharedBase extends SharedRoot {}

interface SharedLeft extends SharedBase {}

interface SharedRight extends SharedBase {}

class SharedBoth implements SharedLeft, SharedRight {}

class SharedSub extends SharedBoth {}
