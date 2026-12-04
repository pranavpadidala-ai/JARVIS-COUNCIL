using System.Text;
using System.Text.Json;
using Council.Security;

namespace Council.App.Chat;

/// <summary>Custom instructions, like ChatGPT's "Customize" or Claude's profile preferences.</summary>
public sealed class Personalization
{
    public string Name { get; set; } = string.Empty;
    public string About { get; set; } = string.Empty;
    public string Style { get; set; } = string.Empty;

    public bool IsEmpty =>
        string.IsNullOrWhiteSpace(Name) && string.IsNullOrWhiteSpace(About) && string.IsNullOrWhiteSpace(Style);

    /// <summary>Text appended to the system prompt, or null when nothing is set.</summary>
    public string? ToInstructions()
    {
        if (IsEmpty)
            return null;
        var builder = new StringBuilder();
        if (!string.IsNullOrWhiteSpace(Name))
            builder.Append("Call the user: ").AppendLine(Name.Trim());
        if (!string.IsNullOrWhiteSpace(About))
            builder.Append("About the user: ").AppendLine(About.Trim());
        if (!string.IsNullOrWhiteSpace(Style))
            builder.Append("How to respond: ").AppendLine(Style.Trim());
        return builder.ToString().TrimEnd();
    }
}

/// <summary>
/// Stores personalization under %LOCALAPPDATA%\JARVIS\personalization.dat,
/// encrypted with Windows DPAPI for the current user.
/// </summary>
public sealed class PersonalizationStore
{
    private const int MaxFieldLength = 1500;
    private readonly string _path;

    public PersonalizationStore(string? path = null)
    {
        var localData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        _path = path ?? Path.Combine(
            string.IsNullOrWhiteSpace(localData) ? AppContext.BaseDirectory : localData,
            "JARVIS",
            "personalization.dat");
    }

    public async Task<Personalization> LoadAsync(CancellationToken cancellationToken = default)
    {
        try
        {
            if (!File.Exists(_path))
                return new Personalization();
            var stored = await File.ReadAllTextAsync(_path, cancellationToken);
            var json = LocalMemoryProtector.Unprotect(stored.Trim());
            return JsonSerializer.Deserialize<Personalization>(json) ?? new Personalization();
        }
        catch (Exception ex) when (ex is IOException or JsonException or FormatException or
                                   UnauthorizedAccessException or System.Security.Cryptography.CryptographicException or
                                   PlatformNotSupportedException)
        {
            return new Personalization();
        }
    }

    public async Task SaveAsync(Personalization value, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(value);
        var clean = new Personalization
        {
            Name = Clip(value.Name, 80),
            About = Clip(value.About, MaxFieldLength),
            Style = Clip(value.Style, MaxFieldLength)
        };
        if (clean.IsEmpty)
        {
            if (File.Exists(_path))
                File.Delete(_path);
            return;
        }
        Directory.CreateDirectory(Path.GetDirectoryName(_path)!);
        var json = JsonSerializer.Serialize(clean);
        var payload = OperatingSystem.IsWindows() ? LocalMemoryProtector.Protect(json) : json;
        await File.WriteAllTextAsync(_path, payload, cancellationToken);
    }

    private static string Clip(string? text, int max)
    {
        var trimmed = (text ?? string.Empty).Trim();
        return trimmed.Length <= max ? trimmed : trimmed[..max];
    }
}
