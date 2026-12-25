#!/usr/bin/env python3
"""Owner tool: makes the unlock code for a user's request code.

Setup once (keep the private key OFF GitHub and out of chat):
  openssl ecparam -name prime256v1 -genkey -noout -out owner_private.pem
  openssl ec -in owner_private.pem -pubout -outform DER | base64 -w0
  -> paste that single line into OWNER_PUBKEY_B64 in ProAccess.java

Each request:
  pip install cryptography
  python3 make_unlock_code.py owner_private.pem <REQUEST_CODE>
  -> prints the unlock code; send it to the user, who pastes it in the app.
"""
import base64, sys
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

key = serialization.load_pem_private_key(open(sys.argv[1], 'rb').read(), None)
sig = key.sign(sys.argv[2].strip().encode('utf-8'), ec.ECDSA(hashes.SHA256()))
print(base64.urlsafe_b64encode(sig).decode().rstrip('='))
