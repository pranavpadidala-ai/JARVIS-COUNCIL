# Run your own AI server on Oracle Cloud for the JARVIS phone app

The JARVIS phone app works on its own. It can use Google Gemini or OpenAI with an API key, or
**your own model server**. This guide sets up a free Oracle Cloud VM running
[Ollama](https://ollama.com) that the phone app talks to directly — your laptop does not need to be on.

> These steps were written for this project but not run end-to-end against a live Oracle account.
> Oracle's console labels change; follow the intent of each step.

## 1. Create the VM

1. Sign in to Oracle Cloud and go to **Compute → Instances → Create instance**.
2. Image: **Ubuntu 22.04 or 24.04** (Canonical).
3. Shape: **Ampere (VM.Standard.A1.Flex)**. The Always Free allowance is up to 4 OCPUs and 24 GB RAM in total; choose
   e.g. 4 OCPUs / 24 GB. Availability varies by region — if it says "out of capacity", try another availability domain or later.
4. Add your SSH public key, create the instance, and note its public IP.
5. **Do not open port 11434** in the VCN security list. Ollama has no login; we reach it privately with Tailscale instead.

## 2. Install Ollama and a model

```bash
ssh ubuntu@<public-ip>
curl -fsSL https://ollama.com/install.sh | sh
ollama pull qwen3.5:4b          # or another model that fits in RAM
```

Rough RAM guide (4-bit quantised): 2–4B models ≈ 3–4 GB, 7–9B ≈ 6–8 GB, 14B ≈ 10–12 GB. With 24 GB RAM and no GPU,
3–8B models give usable speed on Ampere CPUs; larger ones work but reply slowly.

Let Ollama listen on all interfaces (it stays private because the firewall stays closed):

```bash
sudo systemctl edit ollama
# add these two lines, save:
# [Service]
# Environment="OLLAMA_HOST=0.0.0.0:11434"
sudo systemctl restart ollama
```

## 3. Connect privately with Tailscale (recommended)

```bash
curl -fsSL https://tailscale.com/install.sh | sh
sudo tailscale up
tailscale ip -4          # e.g. 100.101.102.103
```

Install the Tailscale app on your phone and sign in to the same account.

## 4. Point the phone app at the server

In the JARVIS phone app open **Settings**:

- **AI provider:** Ollama server
- **Server address:** `http://100.101.102.103:11434` (the VM's Tailscale IP)
- **Model:** the exact name you pulled, e.g. `qwen3.5:4b`
- **API key:** leave empty

Tap **Save and test**. JARVIS sends a one-word test request and saves the settings if it gets a reply.

## Alternative: public HTTPS instead of Tailscale

If you don't want Tailscale on the phone, put Ollama behind an HTTPS reverse proxy that **requires a secret key**,
open only port 443, and enter `https://your-domain` as the server address and the secret as the API key (the app sends
it as `Authorization: Bearer <key>`). Never expose port 11434 directly to the internet: anyone could use your server.
An OpenAI-compatible server (vLLM, LiteLLM, etc.) can be used the same way with the "OpenAI-compatible server" provider and a
base URL ending in `/v1`.
