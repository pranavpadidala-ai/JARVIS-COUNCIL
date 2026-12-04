using System.Net.Http.Headers;
using System.Text;
using System.Text.Json.Nodes;
using Council.Core.Models;

namespace Council.App.Chat;

public sealed record ImageGenerationResult(string Text, IReadOnlyList<AIImage> Images);

/// <summary>
/// Creates and edits images with Google Gemini image models, OpenAI GPT Image, or a
/// local image server with an OpenAI-style API (for example LocalAI or
/// stable-diffusion.cpp). Configure with JARVIS_IMAGE_PROVIDER (gemini|openai|local),
/// JARVIS_IMAGE_MODEL (optional), GEMINI_API_KEY / OPENAI_API_KEY, and for local
/// JARVIS_LOCAL_IMAGE_URL (e.g. http://localhost:8080/v1) and optional JARVIS_LOCAL_IMAGE_KEY.
/// </summary>
public sealed class ImageGenerationClient
{
    public const string DefaultGeminiModel = "gemini-3.1-flash-image";
    public const string DefaultOpenAIModel = "gpt-image-2";
    public const string DefaultLocalModel = "stablediffusion";

    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromMinutes(5) };
    private readonly bool _gemini;
    private readonly string _apiKey;
    private readonly string _openAiBase;
    private readonly bool _local;

    private ImageGenerationClient(bool gemini, string apiKey, string model, string? openAiBase = null, bool local = false)
    {
        _gemini = gemini;
        _apiKey = apiKey;
        Model = model;
        _openAiBase = (openAiBase ?? "https://api.openai.com/v1").TrimEnd('/');
        _local = local;
    }

    public string Model { get; }
    public string ProviderName => _gemini ? "Gemini" : _local ? "Local image server" : "OpenAI";
    public bool IsLocal => _local;

    /// <summary>Returns a client from environment variables, or null with the reason.</summary>
    public static ImageGenerationClient? FromEnvironment(out string? problem)
    {
        problem = null;
        var choice = (Environment.GetEnvironmentVariable("JARVIS_IMAGE_PROVIDER") ?? string.Empty).Trim().ToLowerInvariant();
        var geminiKey = Environment.GetEnvironmentVariable("GEMINI_API_KEY");
        var openAiKey = Environment.GetEnvironmentVariable("OPENAI_API_KEY");
        var model = Environment.GetEnvironmentVariable("JARVIS_IMAGE_MODEL");
        var localUrl = Environment.GetEnvironmentVariable("JARVIS_LOCAL_IMAGE_URL");

        if (choice == "local" || (choice.Length == 0 && !string.IsNullOrWhiteSpace(localUrl) &&
                                  string.IsNullOrWhiteSpace(geminiKey) && string.IsNullOrWhiteSpace(openAiKey)))
        {
            if (string.IsNullOrWhiteSpace(localUrl) || !Uri.TryCreate(localUrl.Trim(), UriKind.Absolute, out _))
            {
                problem = "Set JARVIS_LOCAL_IMAGE_URL to your local image server's OpenAI-style address, e.g. http://localhost:8080/v1.";
                return null;
            }
            return new ImageGenerationClient(false, Environment.GetEnvironmentVariable("JARVIS_LOCAL_IMAGE_KEY")?.Trim() ?? string.Empty,
                string.IsNullOrWhiteSpace(model) ? DefaultLocalModel : model.Trim(), localUrl.Trim(), local: true);
        }

        var useGemini = choice switch
        {
            "gemini" => true,
            "openai" => false,
            _ => !string.IsNullOrWhiteSpace(geminiKey) || string.IsNullOrWhiteSpace(openAiKey)
        };
        var key = useGemini ? geminiKey : openAiKey;
        if (string.IsNullOrWhiteSpace(key))
        {
            problem = "Image creation needs a Google Gemini or OpenAI API key, or a local image server. Set GEMINI_API_KEY (or OPENAI_API_KEY) " +
                      "for your Windows user and restart JARVIS — or JARVIS_IMAGE_PROVIDER=local with JARVIS_LOCAL_IMAGE_URL. Optional: JARVIS_IMAGE_MODEL.";
            return null;
        }
        return new ImageGenerationClient(useGemini, key.Trim(),
            string.IsNullOrWhiteSpace(model) ? (useGemini ? DefaultGeminiModel : DefaultOpenAIModel) : model.Trim());
    }

    /// <summary>Creates an image from <paramref name="prompt"/>, editing <paramref name="inputs"/> when given.</summary>
    public Task<ImageGenerationResult> GenerateAsync(
        string prompt,
        IReadOnlyList<AIImage> inputs,
        string? aspectRatio,
        CancellationToken cancellationToken = default) =>
        _gemini
            ? GeminiAsync(prompt, inputs, aspectRatio, cancellationToken)
            : OpenAIAsync(prompt, inputs, aspectRatio, cancellationToken);

    private async Task<ImageGenerationResult> GeminiAsync(string prompt, IReadOnlyList<AIImage> inputs, string? aspectRatio, CancellationToken cancellationToken)
    {
        var parts = new JsonArray { new JsonObject { ["text"] = prompt } };
        foreach (var image in inputs)
        {
            parts.Add(new JsonObject
            {
                ["inlineData"] = new JsonObject { ["mimeType"] = image.MimeType, ["data"] = Convert.ToBase64String(image.Data) }
            });
        }
        var generation = new JsonObject { ["responseModalities"] = new JsonArray("TEXT", "IMAGE") };
        if (aspectRatio is not null)
            generation["imageConfig"] = new JsonObject { ["aspectRatio"] = aspectRatio };
        var body = new JsonObject
        {
            ["contents"] = new JsonArray { new JsonObject { ["role"] = "user", ["parts"] = parts } },
            ["generationConfig"] = generation
        };

        using var request = new HttpRequestMessage(HttpMethod.Post,
            $"https://generativelanguage.googleapis.com/v1beta/models/{Uri.EscapeDataString(Model)}:generateContent")
        {
            Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json")
        };
        request.Headers.Add("x-goog-api-key", _apiKey);
        var json = await SendAsync(request, cancellationToken);

        var candidate = json["candidates"]?.AsArray().FirstOrDefault();
        var text = new StringBuilder();
        var images = new List<AIImage>();
        foreach (var part in candidate?["content"]?["parts"]?.AsArray() ?? [])
        {
            if (part?["thought"]?.GetValue<bool>() == true)
                continue;
            var inline = part?["inlineData"] ?? part?["inline_data"];
            var data = inline?["data"]?.GetValue<string>();
            if (!string.IsNullOrEmpty(data))
            {
                var mime = inline?["mimeType"]?.GetValue<string>() ?? inline?["mime_type"]?.GetValue<string>() ?? "image/png";
                images.Add(new AIImage("image", mime, Convert.FromBase64String(data)));
            }
            else if (part?["text"]?.GetValue<string>() is { Length: > 0 } piece)
            {
                text.Append(piece);
            }
        }
        if (images.Count == 0)
        {
            var reason = json["promptFeedback"]?["blockReason"]?.GetValue<string>() ?? candidate?["finishReason"]?.GetValue<string>();
            throw new InvalidOperationException(
                "No image was created" + (reason is null or "STOP" ? "." : $" ({reason}).") +
                (text.Length > 0 ? "\n\n" + text.ToString().Trim() : " Try describing it differently."));
        }
        return new ImageGenerationResult(text.ToString().Trim(), images);
    }

    private async Task<ImageGenerationResult> OpenAIAsync(string prompt, IReadOnlyList<AIImage> inputs, string? aspectRatio, CancellationToken cancellationToken)
    {
        var size = aspectRatio switch
        {
            "16:9" or "3:2" or "4:3" or "21:9" => "1536x1024",
            "9:16" or "2:3" or "3:4" => "1024x1536",
            _ => "1024x1024"
        };

        HttpRequestMessage request;
        if (inputs.Count == 0)
        {
            var body = new JsonObject { ["model"] = Model, ["prompt"] = prompt, ["n"] = 1, ["size"] = size };
            request = new HttpRequestMessage(HttpMethod.Post, _openAiBase + "/images/generations")
            {
                Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json")
            };
        }
        else
        {
            var form = new MultipartFormDataContent
            {
                { new StringContent(Model), "model" },
                { new StringContent(prompt), "prompt" },
                { new StringContent(size), "size" }
            };
            for (var i = 0; i < inputs.Count; i++)
            {
                var content = new ByteArrayContent(inputs[i].Data);
                content.Headers.ContentType = new MediaTypeHeaderValue(inputs[i].MimeType);
                var extension = inputs[i].MimeType switch { "image/png" => "png", "image/webp" => "webp", _ => "jpg" };
                form.Add(content, "image[]", $"image{i}.{extension}");
            }
            request = new HttpRequestMessage(HttpMethod.Post, _openAiBase + "/images/edits") { Content = form };
        }
        if (!string.IsNullOrEmpty(_apiKey))
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", _apiKey);
        JsonNode json;
        using (request)
            json = await SendAsync(request, cancellationToken);

        var images = new List<AIImage>();
        var revised = string.Empty;
        foreach (var item in json["data"]?.AsArray() ?? [])
        {
            if (item?["b64_json"]?.GetValue<string>() is { Length: > 0 } b64)
                images.Add(new AIImage("image", "image/png", Convert.FromBase64String(b64)));
            else if (item?["url"]?.GetValue<string>() is { Length: > 0 } url)
                images.Add(new AIImage("image", "image/png", await Http.GetByteArrayAsync(url, cancellationToken)));
            revised = item?["revised_prompt"]?.GetValue<string>() ?? revised;
        }
        if (images.Count == 0)
            throw new InvalidOperationException("No image was created. Try describing it differently.");
        return new ImageGenerationResult(string.IsNullOrWhiteSpace(revised) ? string.Empty : "_" + revised.Trim() + "_", images);
    }

    private static async Task<JsonNode> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        using var response = await Http.SendAsync(request, cancellationToken);
        var text = await response.Content.ReadAsStringAsync(cancellationToken);
        if (!response.IsSuccessStatusCode)
        {
            string? message = null;
            try
            {
                var error = JsonNode.Parse(text)?["error"];
                message = error is JsonObject ? error["message"]?.GetValue<string>() : error?.GetValue<string>();
            }
            catch (System.Text.Json.JsonException)
            {
            }
            var status = (int)response.StatusCode;
            throw new InvalidOperationException(status switch
            {
                401 or 403 => $"The image provider rejected the API key (HTTP {status}).",
                404 => $"Image model not found (HTTP 404). Check JARVIS_IMAGE_MODEL.",
                429 => "Image quota or rate limit reached (HTTP 429). Try again shortly.",
                _ => $"Image request failed (HTTP {status})."
            } + (string.IsNullOrWhiteSpace(message) ? string.Empty : "\n" + message));
        }
        return JsonNode.Parse(text) ?? throw new InvalidOperationException("The image provider returned an empty response.");
    }
}
