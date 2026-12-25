using System.Net;
using System.Net.Http.Headers;

namespace SB3Utage.Launcher;

/// <summary>The launcher's one HTTP client (Updater.open on Android: redirects followed, 15 s to answer).</summary>
public static class Net
{
    public static readonly HttpClient Client = Create(true);

    /// <summary>For requests with a member's code: never redirected, so the code goes to the library itself and nowhere else.</summary>
    public static readonly HttpClient Direct = Create(false);

    private static HttpClient Create(bool redirects)
    {
        var handler = new SocketsHttpHandler
        {
            AllowAutoRedirect = redirects,  // GitHub's downloads redirect to its file host
            ConnectTimeout = TimeSpan.FromSeconds(15),
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate,
        };
        var client = new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
        client.DefaultRequestHeaders.UserAgent.Add(new ProductInfoHeaderValue("SB3Utage-PC-Launcher", Version));
        return client;
    }

    /// <summary>The launcher's version ("1.0.8", or "1.0.8.1" for a hotfix).</summary>
    public static string Version
    {
        get
        {
            var version = typeof(Net).Assembly.GetName().Version;
            if (version == null) return "0";
            return version.Revision > 0 ? $"{version.Major}.{version.Minor}.{version.Build}.{version.Revision}" : $"{version.Major}.{version.Minor}.{version.Build}";
        }
    }

    /// <summary>The text at `url`, or null on 404. Thrown when it can't be reached or answers otherwise.</summary>
    public static async Task<string?> GetText(string url, string? accept, CancellationToken cancel)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, url);
        if (accept != null) request.Headers.Accept.ParseAdd(accept);
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        timeout.CancelAfter(TimeSpan.FromSeconds(30));
        using var response = await Client.SendAsync(request, HttpCompletionOption.ResponseContentRead, timeout.Token).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.NotFound) return null;
        if (!response.IsSuccessStatusCode) throw new HttpRequestException(Tr.T("The server answered ") + (int)response.StatusCode);
        return await response.Content.ReadAsStringAsync(timeout.Token).ConfigureAwait(false);
    }

    /// <summary>True when `remote` ("0.2.1") is a later version than `local` (Updater.isNewer).</summary>
    public static bool IsNewer(string remote, string local)
    {
        var a = remote.Split('.');
        var b = local.Split('.');
        for (var i = 0; i < Math.Max(a.Length, b.Length); ++i)
        {
            int x = i < a.Length ? Number(a[i]) : 0, y = i < b.Length ? Number(b[i]) : 0;
            if (x != y) return x > y;
        }
        // Same numbers: a release is newer than the staging and -dev test builds and the candidates (-rc) before it.
        return new[] { "staging", "-dev", "-rc" }.Any(kind => local.Contains(kind) && !remote.Contains(kind));
    }

    private static int Number(string part)
    {
        var value = 0;
        for (var i = 0; i < part.Length && char.IsAsciiDigit(part[i]); ++i) value = value * 10 + (part[i] - '0');
        return value;
    }
}
