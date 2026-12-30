# The images the tests use, by the name after AS. Nothing is built from this file: clients.py reads
# it, and so does Dependabot, which opens a pull request when a client has a new version. That runs
# the tests, so a client that MegaRepo cannot deal with shows up there and not at a user's.
#
# The digests make it safe to pull from a mirror when Docker Hub refuses to answer.

# Clients. The small variants: a runner of GitHub has 14 GB for everything.
FROM docker:29.10.2-dind@sha256:2e5afaf0dca61bfd7da2939d4d446772b9fdcd2f9da0d18a4613d4a454dfb30c AS docker
FROM moby/buildkit:v0.35.2@sha256:806a47f64ca083ba5729962932a9a5221cce2caf09948e20e671161835091f0c AS buildkit
FROM quay.io/podman/stable:v6.2.1@sha256:d444a2600621a0e81e26259fcb79addb4bcf57a64376ce32d91410aa31e28927 AS podman
FROM quay.io/buildah/stable:v1.46.1@sha256:918052682ada50790534c78ff09e63930317456cc8b5991cfcd8f97334d9e2ef AS buildah
FROM quay.io/skopeo/stable:v1.25.1@sha256:a76b80ff45432d45545754fa9af0ecb9a194a2108f1f4160af5c4e429dd2b208 AS skopeo
FROM gcr.io/go-containerregistry/crane:debug@sha256:e78770b31258a3846f878036d9c1f63fbe4c871f9f56990bf77fd95c013e3c1b AS crane
FROM alpine/helm:4.3.3@sha256:7a67b35df96f2ebc295072d4748a82853224c8ea70eed5aaddc107482d0589ba AS helm4
FROM alpine/helm:3.22.2@sha256:2dba0a1e8a094be67eeb5e816998dcf21d7ca3b717382f85a14263824bcc2cca AS helm3
FROM maven:3.10.3-eclipse-temurin-21-alpine@sha256:b89cbcae2f19f63762f2d10964c2e3d87000ad8532ff04c4cebc19ef0d115f2e AS maven3
FROM maven:4.0.0-rc-7-eclipse-temurin-21-alpine@sha256:e914694317820283ba0938f346f9ad319b977a6a84567bd5e65b960c2d15ef37 AS maven4
FROM gradle:9.9.4-jdk21-alpine@sha256:0fc337f6b63a01c3f3dc26b7b4cf8d540578e28d07b157d1aee7e0cfb9c8ac1f AS gradle
FROM node:26.15.1-slim@sha256:a74d637856659a6f5bb7e8e815a0c9c0be1901711ae0d0279c1e8a53e8d0c27e AS node
FROM python:3.15.3-slim@sha256:0f67aa500f18586fe4e9bb124c4431661e28e5254fddab76027fc8b8fc751b8a AS python
FROM ghcr.io/astral-sh/uv:0.14.0-python3.14-trixie-slim@sha256:e77ac878fd4efce2e1def4c187ce5c96b81ad57ef7a744adb29e668650479e02 AS uv
FROM mcr.microsoft.com/dotnet/sdk:10.0.405@sha256:20ea3ff66cb468380b277c332b64cf816a385e44179a11f43fbd9385de4b0f60 AS dotnet10
FROM mcr.microsoft.com/dotnet/sdk:11.0.101@sha256:d50f6bd1a60bcc7a16eb0ea542e5663a7ddba5308a35f106c53e5c4465873831 AS dotnet11

# Upstreams of the proxy repositories
FROM registry:3.1.5@sha256:b16f50434f3fc0f545c4b340b166b0d80f229c027859729bff1407396d006586 AS registry
FROM verdaccio/verdaccio:7.2.1@sha256:066adb1fff3cb19118d2a67165f59b12cf32b2d54fbe23b67f657dc65c9ed7d3 AS verdaccio
FROM pypiserver/pypiserver:v2.4.3@sha256:038126afe344248e83f938c1fd889a064c683322074373636821099a721f1fcf AS pypiserver
FROM bagetter/bagetter:1.6.6@sha256:f43205c33127fd67bd8ed63dd4044ba1e1c26c13c6066b7169096e2706cc1db2 AS bagetter

# What MegaRepo runs with, and what the tests need besides
FROM nginx:1.30.9-alpine@sha256:83cc137be6094da4a311e2882a048eb15d463ff06250f4c05dd611d27468bdce AS nginx
FROM postgres:16-alpine@sha256:e7642ac3e515e24afb33f63eb6a21f3326e4c0ae6110129f5ef206ee48502c93 AS postgres
FROM busybox:1.38.0@sha256:850f8d5ddea5167d5818f023fbbf809d9dcffc9d3c844e597e26b27b401ab7d5 AS busybox
