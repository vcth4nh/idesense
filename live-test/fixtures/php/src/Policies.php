<?php
// A policy method that the code calls only through a string with its name, as a
// Laravel gate does: a class constant holds the name, and the gate calls the
// method whose name is the ability.
namespace Demo;

// The constant holds the name of the method below it.
class AlbumPolicy
{
    public const CAN_ACCESS = 'canAccess';

    public function canAccess(?string $user): bool
    {
        return $user !== null;
    }
}

// The gate calls the policy method whose name is the ability.
class Gate
{
    public static function check(string $ability, AlbumPolicy $policy, ?string $user): bool
    {
        return $policy->{$ability}($user);
    }

    public static function openAlbum(AlbumPolicy $policy, ?string $user): bool
    {
        return self::check(AlbumPolicy::CAN_ACCESS, $policy, $user);
    }
}
