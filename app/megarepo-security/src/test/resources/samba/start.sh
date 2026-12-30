#!/bin/sh
# Creates the domain corp.example.com and a certificate for "localhost" and "dc1.corp.example.com" from an
# authority of its own, /tls/ca.crt. The password of CORP\Administrator is ADMIN_PASSWORD.
set -eu
if [ ! -e /etc/samba/smb.conf ]; then
    mkdir -p /tls && cd /tls
    openssl req -x509 -newkey rsa:2048 -nodes -days 30 -keyout ca.key -out ca.crt -subj "/CN=Test CA of CORP"
    echo "subjectAltName=DNS:dc1.corp.example.com,DNS:localhost" > names
    openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr -subj "/CN=dc1.corp.example.com"
    openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial -days 30 -out server.crt -extfile names
    chmod 600 ./*.key

    # A container may not set the security attributes that Samba uses by default.
    samba-tool domain provision --realm=CORP.EXAMPLE.COM --domain=CORP --server-role=dc --dns-backend=NONE \
        --adminpass="$ADMIN_PASSWORD" --host-name=dc1 \
        --option="vfs objects = dfs_samba4 acl_xattr xattr_tdb" --option="acl_xattr:security_acl_name = user.NTACL"
    sed -i '/^\[global\]/a\
	tls certfile = /tls/server.crt\
	tls keyfile = /tls/server.key\
	tls cafile = /tls/ca.crt' /etc/samba/smb.conf
fi
exec samba --foreground --no-process-group --debug-stdout
