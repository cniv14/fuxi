#include <windows.h>
#include <bcrypt.h>

// Android Cipher AES/GCM/NoPadding wire format: nonce[12] || data || tag[16].
extern "C" __declspec(dllexport) int ClipGcm(int seal, PUCHAR key, PUCHAR nonce,
        PUCHAR input, ULONG length, PUCHAR output, PUCHAR tag) {
    BCRYPT_ALG_HANDLE alg = nullptr;
    BCRYPT_KEY_HANDLE handle = nullptr;
    ULONG count = 0;
    BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO info;
    BCRYPT_INIT_AUTH_MODE_INFO(info);
    info.pbNonce = nonce;
    info.cbNonce = 12;
    info.pbTag = tag;
    info.cbTag = 16;
    if (BCryptOpenAlgorithmProvider(&alg, BCRYPT_AES_ALGORITHM, nullptr, 0) < 0) return 0;
    bool ok = BCryptSetProperty(alg, BCRYPT_CHAINING_MODE, (PUCHAR)BCRYPT_CHAIN_MODE_GCM,
                               sizeof(BCRYPT_CHAIN_MODE_GCM), 0) >= 0 &&
              BCryptGenerateSymmetricKey(alg, &handle, nullptr, 0, key, 32, 0) >= 0 &&
              (seal ? BCryptEncrypt : BCryptDecrypt)(handle, input, length, &info,
                    nullptr, 0, output, length, &count, 0) >= 0 && count == length;
    if (handle) BCryptDestroyKey(handle);
    BCryptCloseAlgorithmProvider(alg, 0);
    return ok;
}
