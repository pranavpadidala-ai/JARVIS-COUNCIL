using System.Text.RegularExpressions;

namespace Council.App.Chat;

/// <summary>
/// Recognises chat messages that ask for a picture ("draw a cat", "create an
/// image of…"), follow-ups that edit the last picture ("make it blue"), and the
/// aspect ratio implied by the request.
/// </summary>
public static partial class ImageRequestDetector
{
    public static bool LooksLikeImageRequest(string prompt)
    {
        var p = (prompt ?? string.Empty).Trim().ToLowerInvariant();
        if (p.Length == 0 || p.Length > 600 || p.StartsWith("how ") || p.StartsWith("what ") || p.StartsWith("why ") || p.Contains("prompt for"))
            return false;
        return DrawVerb().IsMatch(p) || CreateNoun().IsMatch(p);
    }

    public static bool LooksLikeImageEdit(string prompt) =>
        EditVerb().IsMatch((prompt ?? string.Empty).Trim().ToLowerInvariant());

    /// <summary>An aspect ratio such as "16:9", or null for the model's default (square).</summary>
    public static string? AspectRatioFor(string prompt)
    {
        var p = (prompt ?? string.Empty).ToLowerInvariant();
        var explicitRatio = Ratio().Match(p);
        if (explicitRatio.Success)
            return explicitRatio.Value;
        if (p.Contains("phone wallpaper") || p.Contains("portrait") || p.Contains("vertical") || p.Contains("story") || p.Contains("poster"))
            return "9:16";
        if (p.Contains("wallpaper") || p.Contains("landscape") || p.Contains("widescreen") || p.Contains("banner") || p.Contains("thumbnail") || p.Contains("cinematic"))
            return "16:9";
        if (p.Contains("square") || p.Contains("logo") || p.Contains("icon") || p.Contains("profile picture") || p.Contains("sticker"))
            return "1:1";
        return null;
    }

    [GeneratedRegex(@"^(please\s+)?(draw|paint|sketch|illustrate|imagine)\b")]
    private static partial Regex DrawVerb();

    [GeneratedRegex(@"^(please\s+|can you\s+|could you\s+)?(generate|create|make|design|render|produce|give me)\b.{0,40}\b(image|picture|photo|pic|drawing|illustration|logo|poster|wallpaper|artwork|painting|sketch|icon|sticker|banner|thumbnail|cartoon|portrait)\b")]
    private static partial Regex CreateNoun();

    [GeneratedRegex(@"^(now |ok |okay |please )?(make|change|add|remove|turn|put|replace|edit|recolou?r|zoom|crop|but|instead|try|more|less|same|keep|give (it|him|her|them))\b")]
    private static partial Regex EditVerb();

    [GeneratedRegex(@"\b(1:1|16:9|9:16|4:3|3:4|3:2|2:3|21:9|5:4|4:5)\b")]
    private static partial Regex Ratio();
}
