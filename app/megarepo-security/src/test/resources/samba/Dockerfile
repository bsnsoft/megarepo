# A domain controller of Active Directory made of Samba, for tests only.
FROM debian:trixie-slim
RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
        samba-ad-dc samba-ad-provision python3-samba winbind ldb-tools openssl \
    && rm -rf /var/lib/apt/lists/* /etc/samba/smb.conf
COPY start.sh /start.sh
EXPOSE 636 3269
CMD ["sh", "/start.sh"]
