package com.jetbrains.python.psi

interface PyQualifiedNameOwner : PyElement {
    fun getQualifiedName(): String?
}
