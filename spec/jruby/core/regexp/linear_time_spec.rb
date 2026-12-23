require 'jruby'

describe "Regexp.linear_time? on JRuby" do
  it "returns false when only per-attempt memoization is available" do
    regexp = /\Acolou?r\z/

    expect(JRuby.reference(regexp).getPattern.supportsMatchMemoization).to be(true)
    expect(Regexp.linear_time?(regexp)).to be(false)
    expect(Regexp.linear_time?(regexp.source, regexp.options)).to be(false)
    expect(regexp.match?("colour")).to be(true)
    expect(regexp.match?("collar")).to be(false)
  end

  it "returns true only for patterns without backtracking choice points" do
    ["a", "ab\\d", "\\Aword\\z"].each do |source|
      regexp = Regexp.new(source)

      expect(Regexp.linear_time?(regexp)).to be(true), source
      expect(Regexp.linear_time?(source, regexp.options)).to be(true), source
    end

    ["a|b", "[a-z]+", "a*", "(?:a?|b?)*", "(a)\\1"].each do |source|
      expect(Regexp.linear_time?(source)).to be(false), source
    end
  end

  it "keeps the no-backtracking result across search and encoding options" do
    anchored = /\Aword\z/i
    unanchored = /word/i
    binary = /[\x80-\xff]/n

    expect(Regexp.linear_time?(anchored)).to be(true)
    expect(Regexp.linear_time?(anchored.source, anchored.options)).to be(true)
    expect(Regexp.linear_time?(unanchored)).to be(true)
    expect(Regexp.linear_time?(binary)).to be(true)
    expect(Regexp.linear_time?(binary.source, binary.options)).to be(true)
    expect(Regexp.linear_time?("word", Regexp::IGNORECASE | Regexp::MULTILINE)).to be(true)
    expect(unanchored.match?("prefix WORD suffix")).to be(true)
    expect(unanchored.match?("prefix and many near misses worx")).to be(false)
  end
end
