@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.michelle.raouf.fetch_jet.platform.win

import kotlinx.cinterop.*
import platform.windows.*

internal fun winRestrictToOwner(path: String): Boolean = memScoped {
    val info = winFileInfo(path) ?: return false
    if (info.attributes and FILE_ATTRIBUTE_REPARSE_POINT.toUInt() != 0u) return false
    val token = alloc<HANDLEVar>()
    if (OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY.toUInt(), token.ptr) == 0) return false
    val user = try {
        val size = alloc<UIntVar>()
        GetTokenInformation(token.value, TokenUser, null, 0u, size.ptr)
        if (size.value == 0u) return false
        val storage = allocArray<ByteVar>(size.value.toInt())
        if (GetTokenInformation(token.value, TokenUser, storage, size.value, size.ptr) == 0) return false
        storage.reinterpret<TOKEN_USER>().pointed.User.Sid ?: return false
    } finally {
        CloseHandle(token.value)
    }
    val handle = CreateFileW(winLongPath(path), READ_CONTROL.toUInt() or WRITE_DAC.toUInt(),
        FILE_SHARE_READ.toUInt() or FILE_SHARE_WRITE.toUInt(), null, WIN_OPEN_EXISTING,
        FILE_FLAG_BACKUP_SEMANTICS.toUInt() or FILE_FLAG_OPEN_REPARSE_POINT.toUInt(), null)
    if (handle == INVALID_HANDLE_VALUE) return false
    try {
        val details = alloc<BY_HANDLE_FILE_INFORMATION>()
        if (GetFileInformationByHandle(handle, details.ptr) == 0 ||
            details.dwFileAttributes and FILE_ATTRIBUTE_REPARSE_POINT.toUInt() != 0u ||
            (!info.isDirectory && details.nNumberOfLinks != 1u)) return false
        val used = alloc<UIntVar>()
        val security = allocArray<ByteVar>(1024)
        if (GetKernelObjectSecurity(handle, OWNER_SECURITY_INFORMATION.toUInt(), security, 1024u, used.ptr) == 0) return false
        val owner = alloc<PSIDVar>()
        val defaulted = alloc<IntVar>()
        if (GetSecurityDescriptorOwner(security, owner.ptr, defaulted.ptr) == 0 || EqualSid(owner.value, user) == 0) return false
        val acl = allocArray<ByteVar>(1024).reinterpret<ACL>()
        val revision = ACL_REVISION.toUInt()
        if (InitializeAcl(acl, 1024u, revision) == 0) return false
        val inherit = if (info.isDirectory) OBJECT_INHERIT_ACE.toUInt() or CONTAINER_INHERIT_ACE.toUInt() else 0u
        if (AddAccessAllowedAceEx(acl, revision, inherit, FILE_ALL_ACCESS.toUInt(), user) == 0) return false
        val descriptor = alloc<SECURITY_DESCRIPTOR>()
        if (InitializeSecurityDescriptor(descriptor.ptr, SECURITY_DESCRIPTOR_REVISION.toUInt()) == 0 ||
            SetSecurityDescriptorDacl(descriptor.ptr, 1, acl, 0) == 0) return false
        SetKernelObjectSecurity(handle, DACL_SECURITY_INFORMATION.toUInt() or PROTECTED_DACL_SECURITY_INFORMATION.toUInt(), descriptor.ptr) != 0
    } finally {
        CloseHandle(handle)
    }
}
