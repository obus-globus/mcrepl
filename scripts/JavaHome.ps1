# Shared by scripts whose JDK parameters default to JAVA<N>_HOME environment variables.
function Assert-JavaHome([string] $Value, [string] $Parameter, [string] $Variable) {
    if ([string]::IsNullOrWhiteSpace($Value)) {
        throw "No JDK for -${Parameter}: pass -$Parameter <JDK directory or java executable> or set `$env:$Variable."
    }
    return $Value
}
