
process FOO {
    input:
    val x

    script:
    "true"
}

workflow {
    file('foo.txt').text = 'foo'
    ch = channel.of(1)
    FOO(ch)
}
