"""Print the crypto/frame test vectors used in EncryptionTest.kt (run with the PC app's venv)."""
import hashlib
from bluetti_bt_lib.bluetooth import encryption as E
from bluetti_bt_lib.registers import ReadableRegisters, WriteableRegister
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives import hashes, serialization

enc = E.BluettiEncryption()
challenge = bytes.fromhex("a1b2c3d4")
body = bytes([1, 4]) + challenge
msg = b"**" + body + E.hexsum(body, 2)
reply = enc.msg_challenge(E.Message(msg))
print("CHALLENGE_MSG", msg.hex())
print("CHALLENGE_REPLY", reply.hex())
print("UNSECURE_KEY", enc.unsecure_aes_key.hex())
print("UNSECURE_IV", enc.unsecure_aes_iv.hex())
plain = bytes.fromhex("0103006600016415")
print("FIXED_IV_FRAME", enc.aes_encrypt(plain, enc.unsecure_aes_key, enc.unsecure_aes_iv).hex())
key = bytes(range(32))
print("SECURE_KEY", key.hex())
print("SEEDED_FRAME", enc.aes_encrypt(bytes.fromhex("010302005779ba"), key, None).hex())

# A station key signed by a test signing key (stand-in for K2).
signing = ec.derive_private_key(0x1234567890ABCDEF1234567890ABCDEF, ec.SECP256R1())
print("TEST_K2_DER", signing.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo).hex())
station = ec.derive_private_key(0xCAFEBABE, ec.SECP256R1())
pub = E.pubkey_to_bytes(station.public_key())
sig = E.der_to_raw_ecdsa(signing.sign(pub + enc.unsecure_aes_iv, ec.ECDSA(hashes.SHA256())))
b = bytes([4, 0x80]) + pub + sig
print("PEER_PUBKEY_MSG", (b"**" + b + E.hexsum(b, 2)).hex())

l1 = ec.derive_private_key(int(E.PRIVATE_KEY_L1, 16), ec.SECP256R1())
print("L1_PUBLIC_DER", l1.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo).hex())
print("READ_102_1", bytes(ReadableRegisters(102, 1)).hex())
print("WRITE_2012_0", bytes(WriteableRegister(2012, 0)).hex())
print("READ_140_7", bytes(ReadableRegisters(140, 7)).hex())
