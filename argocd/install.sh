#!/usr/bin/env bash
# Cài Argo CD lên cụm Kubernetes qua host trong inventory.ini [argocd_k8s]
set -euo pipefail
cd "$(dirname "$0")"
[[ -f inventory.ini ]] || { echo "Chưa có inventory.ini — cp inventory.example.ini inventory.ini rồi sửa host"; exit 1; }
ansible-playbook argocd.yml "$@"
