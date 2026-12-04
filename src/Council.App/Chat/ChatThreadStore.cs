using System.Text.Json;
using Council.Core.Models;
using Council.Security;

namespace Council.App.Chat;

/// <summary>One saved desktop chat thread (visible user/assistant turns only).</summary>
public sealed class ChatThread
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public string Title { get; set; } = "New chat";
    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.Now;
    public DateTimeOffset UpdatedAt { get; set; } = DateTimeOffset.Now;
    public bool Pinned { get; set; }

    /// <summary>Temporary chats are never written to disk or shown in history.</summary>
    [System.Text.Json.Serialization.JsonIgnore]
    public bool Temporary { get; set; }

    public List<ChatThreadMessage> Messages { get; set; } = [];

    public IEnumerable<AIMessage> ToAIMessages() =>
        Messages.Select(message => new AIMessage(message.Role, Describe(message)));

    private static string Describe(ChatThreadMessage message)
    {
        var text = message.Content;
        if (message.Attachments is { Count: > 0 })
            text += (message.Role == "user" ? "\n[Attached: " : "\n[Files created: ") +
                    string.Join(", ", message.Attachments.Select(Path.GetFileName)) + "]";
        if (message.Images is { Count: > 0 })
            text += "\n[JARVIS created image(s): " + string.Join(", ", message.Images.Select(Path.GetFileName)) + "]";
        return text.Trim();
    }
}

public sealed class ChatThreadMessage
{
    public string Role { get; set; } = "user";
    public string Content { get; set; } = string.Empty;
    public DateTimeOffset At { get; set; } = DateTimeOffset.Now;
    public string? Model { get; set; }

    /// <summary>Full paths of files the user attached to this message.</summary>
    public List<string>? Attachments { get; set; }

    /// <summary>Full paths of images JARVIS created for this reply.</summary>
    public List<string>? Images { get; set; }

    /// <summary>The user asked for a picture; regenerating makes a new one.</summary>
    public bool ImageRequest { get; set; }
}

/// <summary>
/// Stores ChatGPT/Claude-style chat threads for the desktop app under
/// %LOCALAPPDATA%\JARVIS\Chats. Each file is encrypted with Windows DPAPI for
/// the current user. Credentials are never written here.
/// </summary>
public sealed class ChatThreadStore
{
    private const int MaxThreads = 300;
    private const int MaxMessagesPerThread = 400;
    private static readonly JsonSerializerOptions Options = new() { WriteIndented = false };
    private readonly string _directory;

    public ChatThreadStore(string? directory = null)
    {
        var localData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        _directory = directory ?? Path.Combine(
            string.IsNullOrWhiteSpace(localData) ? AppContext.BaseDirectory : localData,
            "JARVIS",
            "Chats");
    }

    public string DirectoryPath => _directory;

    public async Task<IReadOnlyList<ChatThread>> ListAsync(CancellationToken cancellationToken = default)
    {
        if (!Directory.Exists(_directory))
            return [];

        var threads = new List<ChatThread>();
        foreach (var file in Directory.EnumerateFiles(_directory, "*.chat"))
        {
            cancellationToken.ThrowIfCancellationRequested();
            var thread = await TryReadAsync(file, cancellationToken);
            if (thread is not null)
                threads.Add(thread);
        }

        return threads
            .OrderByDescending(thread => thread.Pinned)
            .ThenByDescending(thread => thread.UpdatedAt)
            .Take(MaxThreads)
            .ToList();
    }

    public async Task SaveAsync(ChatThread thread, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(thread);
        if (thread.Temporary)
            return;
        if (!IsSafeId(thread.Id))
            throw new ArgumentException("Invalid chat thread id.", nameof(thread));

        if (thread.Messages.Count > MaxMessagesPerThread)
            thread.Messages = thread.Messages.TakeLast(MaxMessagesPerThread).ToList();

        Directory.CreateDirectory(_directory);
        var json = JsonSerializer.Serialize(thread, Options);
        var payload = OperatingSystem.IsWindows() ? LocalMemoryProtector.Protect(json) : json;

        var path = PathFor(thread.Id);
        var temporaryPath = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            await File.WriteAllTextAsync(temporaryPath, payload, cancellationToken);
            File.Move(temporaryPath, path, overwrite: true);
        }
        finally
        {
            if (File.Exists(temporaryPath))
                File.Delete(temporaryPath);
        }
    }

    public Task DeleteAsync(string id)
    {
        if (IsSafeId(id))
        {
            var path = PathFor(id);
            if (File.Exists(path))
                File.Delete(path);
        }
        return Task.CompletedTask;
    }

    /// <summary>Formats a chat as a Markdown document for export.</summary>
    public static string ToMarkdown(ChatThread thread)
    {
        ArgumentNullException.ThrowIfNull(thread);
        var builder = new System.Text.StringBuilder();
        builder.Append("# ").AppendLine(thread.Title);
        builder.AppendLine();
        builder.Append("_Exported from JARVIS on ").Append(DateTimeOffset.Now.ToString("yyyy-MM-dd HH:mm")).AppendLine("_");
        foreach (var message in thread.Messages)
        {
            builder.AppendLine();
            builder.Append("## ").Append(message.Role == "user" ? "You" : "JARVIS");
            if (message.Role != "user" && !string.IsNullOrWhiteSpace(message.Model))
                builder.Append(" (").Append(message.Model).Append(')');
            builder.AppendLine();
            builder.AppendLine();
            builder.AppendLine(message.Content.Trim());
            foreach (var path in message.Attachments ?? [])
                builder.Append("- Attached: ").AppendLine(Path.GetFileName(path));
            foreach (var path in message.Images ?? [])
                builder.Append("![Created image](").Append(new Uri(path).AbsoluteUri).AppendLine(")");
        }
        return builder.ToString();
    }

    /// <summary>Creates a short sidebar title from the first user prompt.</summary>
    public static string SuggestTitle(string firstPrompt)
    {
        var text = string.Join(' ', (firstPrompt ?? string.Empty)
            .Split((char[])[' ', '\r', '\n', '\t'], StringSplitOptions.RemoveEmptyEntries));
        if (text.StartsWith('/'))
            text = text.TrimStart('/');
        if (string.IsNullOrWhiteSpace(text))
            return "New chat";
        text = char.ToUpperInvariant(text[0]) + text[1..];
        return text.Length <= 48 ? text : text[..45].TrimEnd() + "…";
    }

    private string PathFor(string id) => Path.Combine(_directory, id + ".chat");

    private static bool IsSafeId(string id) =>
        !string.IsNullOrWhiteSpace(id) && id.Length <= 64 && id.All(char.IsAsciiLetterOrDigit);

    private static async Task<ChatThread?> TryReadAsync(string file, CancellationToken cancellationToken)
    {
        try
        {
            var stored = await File.ReadAllTextAsync(file, cancellationToken);
            var json = LocalMemoryProtector.Unprotect(stored.Trim());
            var thread = JsonSerializer.Deserialize<ChatThread>(json, Options);
            return thread is not null && IsSafeId(thread.Id) ? thread : null;
        }
        catch (Exception ex) when (ex is IOException or JsonException or FormatException or
                                   UnauthorizedAccessException or System.Security.Cryptography.CryptographicException or
                                   PlatformNotSupportedException)
        {
            return null;
        }
    }
}
